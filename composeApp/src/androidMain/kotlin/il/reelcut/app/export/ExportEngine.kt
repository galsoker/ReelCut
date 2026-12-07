package il.reelcut.app.export

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import il.reelcut.app.audio.GainAudioProcessor
import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.engine.CutMath
import il.reelcut.app.render.CutFrames
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.model.Project
import il.reelcut.app.engine.TimeMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Builds a Media3 Composition (video clips + mixed voiceover) and exports an MP4 (H.264 + AAC).
 * Everything runs on the device's hardware encoder; no FFmpeg, no server.
 */
@OptIn(UnstableApi::class)
object ExportEngine {

    class ExportFailed(message: String, cause: Throwable? = null) : Exception(message, cause)

    suspend fun export(
        context: Context,
        original: Project,
        settings: ExportSettings,
        onProgress: (stage: String, progress: Float) -> Unit,
    ): Uri {
        // Frame-exact cut points (no partial/duplicate frames, no A/V drift across many jump cuts).
        val project = original.copy(segments = CutMath.normalize(original.segments, original.frameRate))
        val repo = ProjectRepository()
        val dir = repo.projectDir(project.id)
        val video = repo.videoFile(project)
        if (project.segments.isEmpty() || project.outputDurationMs <= 0) throw ExportFailed("אין קטעי וידאו לייצוא")

        onProgress("מכין אודיו…", 0f)
        val mix = AudioMixer.mix(project, dir)
        val mapper = TimeMapper(project.segments)
        val cutOutputs = CutMath.cuts(project.segments).map { it.outputMs }.toLongArray()
        withContext(Dispatchers.IO) { CutFrames.prepare(project) }
        val (outW, outH) = ExportMath.outputSize(project, settings.resolution.maxShortSide)

        val videoItems = project.segments.mapIndexed { i, seg ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(video))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(seg.sourceStartMs)
                        .setEndPositionMs(seg.sourceEndMs)
                        .build()
                ).build()
            val offset = mapper.segmentOutputStarts[i]
            EditedMediaItem.Builder(mediaItem)
                .setEffects(
                    Effects(
                        listOf(GainAudioProcessor(offset, { t -> AudioMixer.originalGain(project, mix.voiceSpeech, t) }, { t -> CutMath.edgeGain(cutOutputs, t) })),
                        ExportEffects.forItem(context, project, mapper, offset, outW, outH, settings.cap30fps),
                    )
                ).build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence(videoItems))
        mix.file?.let { wav ->
            sequences.add(EditedMediaItemSequence(listOf(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(wav))).build())))
        }
        val composition = Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true) // silent track if the source has no audio, keeps players happy
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL) // social apps expect SDR
            .build()

        val fps = if (settings.cap30fps) minOf(project.frameRate, 30f) else project.frameRate
        val bitrate = ExportMath.bitrate(outW, outH, fps)
        val outFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")

        withContext(Dispatchers.Main) { runTransformer(context, composition, outFile, bitrate, onProgress) }

        onProgress("שומר לגלריה…", 0.99f)
        val name = "ReelCut_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val uri = withContext(Dispatchers.IO) {
            try { GallerySaver.save(context, outFile, name) } finally { outFile.delete() }
        }
        onProgress("הושלם", 1f)
        return uri
    }

    /** Must run on a thread with a Looper (main). Cancelling the coroutine cancels the export. */
    private suspend fun runTransformer(
        context: Context,
        composition: Composition,
        outFile: File,
        bitrate: Int,
        onProgress: (String, Float) -> Unit,
    ) = coroutineScope {
        il.reelcut.app.android.ExoPreviewPlayer.pauseAllBackgroundWork()
        lateinit var transformer: Transformer
        val poll = launch {
            val holder = ProgressHolder()
            while (isActive) {
                delay(300)
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress("מייצא… ${holder.progress}%", holder.progress / 100f * 0.98f)
                }
            }
        }
        try {
            suspendCancellableCoroutine { cont ->
                transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .setEnableFallback(true)
                            .build()
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (cont.isActive) cont.resumeWithException(ExportFailed("הייצוא נכשל: ${exportException.errorCodeName}", exportException))
                        }
                    })
                    .build()
                cont.invokeOnCancellation {
                    // Transformer must be called on the thread that created it (main).
                    Handler(Looper.getMainLooper()).post { transformer.cancel(); outFile.delete() }
                }
                transformer.start(composition, outFile.absolutePath)
            }
        } finally {
            poll.cancel()
        }
    }
}
