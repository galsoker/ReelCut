package il.reelcut.app.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.media.Resampler
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.ColorFilters
import il.reelcut.app.model.Segment
import il.reelcut.app.platform.PreviewPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Java2DFrameConverter
import java.io.File
import java.util.concurrent.Executors
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.roundToInt

/**
 * Desktop preview: FFmpeg decodes frames, Java Sound plays the mixed audio and is the master clock.
 * The original audio is decoded once into memory (48 kHz mono) and mixed live with the background track,
 * so volume changes (ducking) apply instantly.
 */
class DesktopPreviewPlayer : PreviewPlayer {
    private val rate = AudioMixer.SAMPLE_RATE
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val decodeThread = Executors.newSingleThreadExecutor { r -> Thread(r, "preview-video").apply { isDaemon = true } }

    val frame = MutableStateFlow<ImageBitmap?>(null)
    private val _pos = MutableStateFlow(0L); override val positionMs: StateFlow<Long> = _pos
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing

    @Volatile private var mapper = TimeMapper(emptyList())
    @Volatile private var segments: List<Segment> = emptyList()
    @Volatile private var video: File? = null
    @Volatile private var original: FloatArray = FloatArray(0)
    @Volatile private var background: FloatArray = FloatArray(0)
    @Volatile private var origVol = 1f
    @Volatile private var bgVol = 1f
    @Volatile private var filters = ColorFilters()
    @Volatile private var onEnded: () -> Unit = {}
    @Volatile private var generation = 0
    private var grabber: FFmpegFrameGrabber? = null
    private var rotation = 0
    private val converter = Java2DFrameConverter()

    override fun load(video: File, segments: List<Segment>, startAtMs: Long) {
        val sameFile = this.video == video
        this.video = video; this.segments = segments; mapper = TimeMapper(segments)
        if (!sameFile) {
            decodeThread.execute {
                grabber?.let { runCatching { it.stop(); it.release() } }
                grabber = FFmpegFrameGrabber(video).also { it.start(); rotation = JavaCvMedia.rotationOf(it) }
            }
            scope.launch { original = runCatching { JavaCvMedia.decodeAudioMono(video, rate) }.getOrDefault(FloatArray(0)) }
        }
        seekTo(startAtMs)
    }

    override fun setBackgroundTrack(file: File?) {
        scope.launch {
            background = if (file == null) FloatArray(0) else runCatching {
                val w = WavIO.read(file); if (w.sampleRate == rate) w.samples else Resampler.resample(w.samples, w.sampleRate, rate)
            }.getOrDefault(FloatArray(0))
        }
    }

    override fun setOriginalVolume(volume: Float) { origVol = volume }
    override fun setBackgroundVolume(volume: Float) { bgVol = volume }
    override fun setFilters(filters: ColorFilters) { this.filters = filters; if (!_playing.value) seekTo(_pos.value) }
    override fun setOnEnded(callback: () -> Unit) { onEnded = callback }

    override fun seekTo(outputMs: Long) {
        val gen = ++generation
        _playing.value = false
        _pos.value = outputMs.coerceAtLeast(0)
        decodeThread.execute { if (gen == generation) showFrameAt(outputMs) }
    }

    override fun pause() { generation++; _playing.value = false }

    override fun play() {
        if (_playing.value) return
        val gen = ++generation
        _playing.value = true
        val startMs = _pos.value
        Thread({ audioLoop(gen, startMs) }, "preview-audio").apply { isDaemon = true; start() }
        decodeThread.execute { videoLoop(gen, startMs) }
    }

    // ------------------------------------------------------------------ audio = master clock

    @Volatile private var clockStartMs = 0L
    @Volatile private var clockStartNanos = 0L
    @Volatile private var line: SourceDataLine? = null

    private fun clockMs(): Long {
        val l = line
        return if (l != null) clockStartMs + l.longFramePosition * 1000 / rate
        else clockStartMs + (System.nanoTime() - clockStartNanos) / 1_000_000
    }

    private fun audioLoop(gen: Int, startMs: Long) {
        clockStartMs = startMs; clockStartNanos = System.nanoTime()
        val total = mapper.outputDurationMs
        val l = runCatching { AudioSystem.getSourceDataLine(PCM48_MONO).apply { open(PCM48_MONO, rate / 10 * 2); start() } }.getOrNull()
        line = l
        var t = startMs * rate / 1000
        val chunk = ByteArray(1024 * 2)
        try {
            while (gen == generation) {
                val outMs = t * 1000 / rate
                if (outMs >= total) { if (gen == generation) { generation++; _playing.value = false; _pos.value = total; onEnded() }; break }
                var k = 0
                while (k < chunk.size) {
                    val om = t * 1000 / rate
                    val src = mapper.outputToSource(om)
                    val oi = (src * rate / 1000).toInt()
                    var s = 0f
                    if (oi in original.indices) s += original[oi] * origVol
                    val bi = t.toInt()
                    if (bi in background.indices) s += background[bi] * bgVol
                    val v = (s.coerceIn(-1f, 1f) * 32767).toInt()
                    chunk[k++] = v.toByte(); chunk[k++] = (v shr 8).toByte()
                    t++
                }
                if (l != null) l.write(chunk, 0, chunk.size) else Thread.sleep(21)
                _pos.value = clockMs().coerceAtMost(total)
            }
        } finally {
            l?.let { runCatching { it.stop(); it.flush(); it.close() } }
            if (line === l) line = null
        }
    }

    // ------------------------------------------------------------------ video

    private fun videoLoop(gen: Int, startMs: Long) {
        val g = grabber ?: return
        var (segIndex, _) = mapper.locate(startMs)
        val segs = segments
        if (segs.isEmpty()) return
        g.timestamp = mapper.outputToSource(startMs) * 1000
        val starts = mapper.segmentOutputStarts
        while (gen == generation) {
            val seg = segs.getOrNull(segIndex) ?: break
            val f = g.grabImage() ?: break
            val srcMs = g.timestamp / 1000
            if (srcMs < seg.sourceStartMs - 50) continue
            if (srcMs >= seg.sourceEndMs) {
                segIndex++
                segs.getOrNull(segIndex)?.let { g.timestamp = it.sourceStartMs * 1000 } ?: break
                continue
            }
            val outMs = starts[segIndex] + (srcMs - seg.sourceStartMs)
            val wait = outMs - clockMs()
            if (wait < -80) continue // late: drop this frame
            if (wait > 0) Thread.sleep(wait.coerceAtMost(200))
            converter.convert(f)?.let { frame.value = render(it) }
        }
    }

    private fun showFrameAt(outputMs: Long) {
        val g = grabber ?: return
        runCatching {
            g.timestamp = mapper.outputToSource(outputMs) * 1000
            g.grabImage()?.let { converter.convert(it) }?.let { frame.value = render(it) }
        }
    }

    /** Preview frames are scaled to ≤ 720 px high for smooth playback, then color-filtered like the export. */
    private fun render(src: java.awt.image.BufferedImage): ImageBitmap {
        val swap = rotation % 180 != 0
        val w0 = if (swap) src.height else src.width
        val h0 = if (swap) src.width else src.height
        val scale = minOf(1f, 720f / h0)
        val img = ImageOps.fit(src, rotation, (w0 * scale).roundToInt().coerceAtLeast(2), (h0 * scale).roundToInt().coerceAtLeast(2))
        ImageOps.applyColor(img, filters, 1f)
        return img.toComposeImageBitmap()
    }

    override fun release() {
        generation++
        scope.cancel()
        decodeThread.execute { grabber?.let { runCatching { it.stop(); it.release() } }; grabber = null }
        decodeThread.shutdown()
    }
}
