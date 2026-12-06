package il.reelcut.app.android

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import il.reelcut.app.export.ExportService
import il.reelcut.app.media.AudioDecoder
import il.reelcut.app.media.VideoProbe
import il.reelcut.app.platform.AudioPreview
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.platform.Exporter
import il.reelcut.app.platform.MediaIO
import il.reelcut.app.platform.PlatformServices
import il.reelcut.app.platform.PreviewPlayer
import il.reelcut.app.platform.VideoInfo
import il.reelcut.app.platform.VoiceRecorderService
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class AndroidPlatform(private val context: Context) : PlatformServices {
    override val isDesktop = false
    override val dataDir: File = context.filesDir
    override val cacheDir: File = context.cacheDir

    override val media = object : MediaIO {
        override suspend fun decodeAudioMono(file: File, sampleRate: Int, onProgress: (Float) -> Unit) = AudioDecoder.decodeMono(file, sampleRate, onProgress)
        override fun probe(file: File): VideoInfo = VideoProbe.probe(file)
        override fun thumbnails(file: File, durationMs: Long, count: Int, heightPx: Int): List<ImageBitmap> =
            VideoProbe.thumbnails(file, durationMs, count, heightPx).map { it.asImageBitmap() }
        override fun writeThumbnail(video: File, atMs: Long, out: File) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(video.absolutePath)
                val frame = r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return
                val scaled = Bitmap.createScaledBitmap(frame, 360, (360f * frame.height / frame.width).toInt().coerceAtLeast(1), true)
                FileOutputStream(out).use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            } finally { r.release() }
        }
        override fun loadImage(file: File): ImageBitmap? = BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
    }

    override val exporter = object : Exporter {
        override fun start(projectId: String, settings: ExportSettings) = ExportService.start(context, projectId, settings)
        override fun cancel() = ExportService.cancel(context)
    }

    override fun createPlayer(): PreviewPlayer = ExoPreviewPlayer(context)
    override fun createRecorder(): VoiceRecorderService = il.reelcut.app.audio.VoiceRecorder()
    override fun createAudioPreview(): AudioPreview = ExoAudioPreview(context)

    /** WorkManager runs the 48-hour cleanup every 6 hours, also when the app is closed. */
    override fun scheduleDraftCleanup() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "draft-cleanup", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DraftCleanupWorker>(6, TimeUnit.HOURS).build(),
        )
    }

    override suspend fun builtInModel(): File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val name = "ggml-ozen-v1-q8_0.bin"
        val out = File(context.filesDir, "models/$name")
        val size = runCatching { context.assets.openFd("models/$name").use { it.length } }.getOrNull()
            ?: runCatching { context.assets.open("models/$name").use { it.available().toLong() } }.getOrNull()
            ?: return@withContext null
        if (!out.exists() || out.length() != size) {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".tmp")
            context.assets.open("models/$name").use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 20) } }
            tmp.renameTo(out)
        }
        out
    }

    override fun openExternally(location: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(location), "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun share(location: String) {
        val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, Uri.parse(location)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "שיתוף ל-TikTok / Reels / Shorts").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
