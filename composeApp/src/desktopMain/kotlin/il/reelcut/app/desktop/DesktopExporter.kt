package il.reelcut.app.desktop

import androidx.compose.ui.graphics.toAwtImage
import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.engine.CutMath
import il.reelcut.app.render.CutFrames
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.media.Resampler
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.Project
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.platform.ExportState
import il.reelcut.app.platform.ExportStatus
import il.reelcut.app.platform.Exporter
import il.reelcut.app.render.FrameRenderer
import il.reelcut.app.subtitles.SubtitleIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.FFmpegFrameRecorder
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.AlphaComposite
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ShortBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.exp

/**
 * Desktop export: FFmpeg decodes each clip, Java2D applies zoom/filters/fade, the shared Compose renderer
 * draws captions and text, FFmpeg encodes H.264 + AAC (MP4, faststart) at the original frame rate.
 */
object DesktopExporter : Exporter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun start(projectId: String, settings: ExportSettings) {
        if (job?.isActive == true) return
        job = scope.launch {
            ExportState.set(ExportStatus.Running(projectId, "מתחיל…", 0f))
            var out: File? = null
            try {
                val repo = ProjectRepository()
                val project = repo.load(projectId) ?: error("הפרויקט לא נמצא")
                val name = "ReelCut_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                out = File(DesktopPaths.exportDir, "$name.mp4")
                export(project, repo, settings, out) { stage, p -> ExportState.set(ExportStatus.Running(projectId, stage, p)) }
                if (settings.alsoSrt && project.captions.isNotEmpty()) {
                    File(DesktopPaths.exportDir, "$name.srt").writeText(SubtitleIO.toSrt(SubtitleIO.cuesFor(project.captions, TimeMapper(project.segments))))
                }
                ExportState.set(ExportStatus.Done(projectId, out.absolutePath, out.absolutePath))
            } catch (e: CancellationException) {
                out?.delete(); ExportState.reset()
            } catch (e: Throwable) {
                out?.delete(); ExportState.set(ExportStatus.Failed(projectId, "הייצוא נכשל: ${e.message}"))
            }
        }
    }

    override fun cancel() { job?.cancel() }

    private suspend fun export(original: Project, repo: ProjectRepository, settings: ExportSettings, out: File, progress: (String, Float) -> Unit) {
        // Frame-exact cut points; constant output frame rate.
        val fps = CutMath.outputFps(if (settings.cap30fps) minOf(original.frameRate, 30f) else original.frameRate)
        val project = original.copy(segments = CutMath.normalize(original.segments, fps))
        val dir = repo.projectDir(project.id)
        val video = repo.videoFile(project)
        CutFrames.prepare(project)
        val cutOutputs = CutMath.cuts(project.segments).map { it.outputMs }.toLongArray()
        val mapper = TimeMapper(project.segments)
        val total = project.outputDurationMs.coerceAtLeast(1)
        val (w, h) = ExportMath.outputSize(project, settings.resolution.maxShortSide)

        // ---- audio: original (mapped to the edit, with volume + smooth ducking) + background mix
        progress("מכין אודיו…", 0f)
        val sr = AudioMixer.SAMPLE_RATE
        val mix = AudioMixer.mix(project, dir)
        val original = runCatching { JavaCvMedia.decodeAudioMono(video, sr) }.getOrDefault(FloatArray(0))
        val bg = mix.file?.let { f -> WavIO.read(f).let { if (it.sampleRate == sr) it.samples else Resampler.resample(it.samples, it.sampleRate, sr) } } ?: FloatArray(0)
        val audio = FloatArray((total * sr / 1000).toInt())
        var gain = AudioMixer.originalGain(project, mix.voiceSpeech, 0)
        val smooth = 1 - exp(-1.0 / (0.015 * sr)).toFloat()
        for (i in audio.indices) {
            val om = i * 1000L / sr
            if (i % 480 == 0) coroutineContext.ensureActive()
            val target = AudioMixer.originalGain(project, mix.voiceSpeech, om)
            gain += (target - gain) * smooth
            val oi = (mapper.outputToSource(om) * sr / 1000).toInt()
            var s = if (oi in original.indices) original[oi] * gain else 0f
            if (i in bg.indices) s += bg[i]
            audio[i] = (s * CutMath.edgeGain(cutOutputs, i * 1000.0 / sr)).coerceIn(-1f, 1f)
        }

        // ---- encoder
        val rec = FFmpegFrameRecorder(out, w, h, 2).apply {
            format = "mp4"
            videoCodec = avcodec.AV_CODEC_ID_H264
            pixelFormat = avutil.AV_PIX_FMT_YUV420P
            frameRate = fps.toDouble()
            videoBitrate = ExportMath.bitrate(w, h, fps)
            setVideoOption("preset", "faster")
            setVideoOption("crf", "19")
            setOption("movflags", "+faststart")
            audioCodec = avcodec.AV_CODEC_ID_AAC
            audioBitrate = 192_000
            sampleRate = sr
            audioChannels = 2
        }
        val frames = FrameRenderer(project, w, h)
        val conv = Java2DFrameConverter()
        val grabber = FFmpegFrameGrabber(video)
        var audioWritten = 0 // samples
        fun writeAudioUntil(ms: Long) {
            val upto = minOf(audio.size, (ms * sr / 1000).toInt())
            while (audioWritten < upto) {
                val n = minOf(4096, upto - audioWritten)
                val sb = ShortBuffer.allocate(n * 2)
                for (k in 0 until n) { val v = (audio[audioWritten + k] * 32767).toInt().toShort(); sb.put(v); sb.put(v) }
                sb.flip()
                rec.recordSamples(sr, 2, sb)
                audioWritten += n
            }
        }
        try {
            rec.start()
            grabber.start()
            val rotation = JavaCvMedia.rotationOf(grabber)
            // Constant frame rate output: for every output frame time pick the source frame showing at that
            // moment (hold / skip as needed). Phone video is VFR; feeding its uneven timestamps to a fixed-rate
            // encoder made frames bunch up and skip, which shows as judder during pans.
            val step = 1000.0 / fps
            var n = 0L
            var overlay: BufferedImage? = null
            fun copyOf(img: BufferedImage) = BufferedImage(img.width, img.height, BufferedImage.TYPE_3BYTE_BGR).also { c ->
                val g = c.createGraphics(); g.drawImage(img, 0, 0, null); g.dispose()
            }
            project.segments.forEachIndexed { si, seg ->
                val outStart = mapper.segmentOutputStarts[si]
                val outEnd = outStart + seg.durationMs
                grabber.timestamp = seg.sourceStartMs * 1000
                var held: BufferedImage? = null
                var pending: BufferedImage? = null
                var pendingMs = 0.0
                var eos = false
                while (n * step < outEnd - 0.5) {
                    coroutineContext.ensureActive()
                    val outMs = n * step
                    val desired = seg.sourceStartMs + (outMs - outStart)
                    while (!eos) {
                        if (pending == null) {
                            val f = grabber.grabImage()
                            if (f == null) { eos = true; break }
                            pendingMs = grabber.timestamp / 1000.0
                            pending = conv.convert(f)?.let { copyOf(it) } ?: continue
                        }
                        if (pendingMs <= desired + step / 2) { held = pending; pending = null } else break
                    }
                    val src = held ?: pending ?: break
                    val om = outMs.toLong()
                    val img = ImageOps.fit(src, rotation, w, h, ExportMath.zoom(project, om, total))
                    ImageOps.applyColor(img, project.filters, 1f)
                    if (frames.hasContent) {
                        val (bmp, changed) = frames.render(om)
                        if (changed || overlay == null) overlay = bmp.toAwtImage()
                        val g = img.createGraphics()
                        g.composite = AlphaComposite.SrcOver
                        g.drawImage(overlay, 0, 0, null)
                        g.dispose()
                    }
                    val fade = ExportMath.fadeFactor(project, om, total)
                    if (fade < 1f) ImageOps.applyColor(img, il.reelcut.app.model.ColorFilters(), fade)
                    rec.record(conv.convert(img)) // sequential frames at a fixed rate = continuous PTS
                    n++
                    writeAudioUntil((n * step).toLong() + 200)
                    progress("מייצא… ${(om * 100 / total)}%", (om.toFloat() / total) * 0.98f)
                }
            }
            writeAudioUntil(total)
            progress("שומר…", 0.99f)
        } finally {
            runCatching { grabber.stop(); grabber.release() }
            runCatching { rec.stop(); rec.release() }
        }
    }
}
