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
        override fun writeFrame(video: File, atMs: Long, shortSide: Int, out: File) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(video.absolutePath)
                val frame = r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return
                val k = minOf(1f, shortSide.toFloat() / minOf(frame.width, frame.height))
                val scaled = if (k < 1f) Bitmap.createScaledBitmap(frame, (frame.width * k).toInt().coerceAtLeast(1), (frame.height * k).toInt().coerceAtLeast(1), true) else frame
                FileOutputStream(out).use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            } finally { r.release() }
        }
        override fun loadImage(file: File): ImageBitmap? = BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        override fun writePng(argb: IntArray, width: Int, height: Int, out: File) {
            val b = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
            FileOutputStream(out).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
        override fun extractFrames(file: File, maxMs: Long, fps: Float, shortSide: Int, outDir: File, onProgress: (Float) -> Unit): Int {
            outDir.mkdirs()
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(file.absolutePath)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val end = minOf(dur, maxMs)
                val n = (end * fps / 1000f).toInt().coerceAtLeast(1)
                var written = 0
                for (i in 0 until n) {
                    val us = (i * 1_000_000L / fps).toLong()
                    val frame = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val scale = shortSide.toFloat() / minOf(frame.width, frame.height)
                    val bmp = if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true) else frame
                    FileOutputStream(java.io.File(outDir, "f_%05d.jpg".format(written))).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    if (bmp !== frame) bmp.recycle(); frame.recycle()
                    written++
                    onProgress((i + 1f) / n)
                }
                return written
            } finally { r.release() }
        }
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

    override suspend fun fastModelDir(): File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val names = runCatching { context.assets.list("models/ozen")?.toList() }.getOrNull().orEmpty()
        if ("encoder.int8.onnx" !in names) return@withContext null
        val out = File(context.filesDir, "models/ozen").apply { mkdirs() }
        val stamp = File(out, ".version")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (stamp.takeIf { it.exists() }?.readText() != version) {
            // Copied once per app install/update: ONNX Runtime needs real files.
            for (n in names) context.assets.open("models/ozen/$n").use { i -> File(out, n).outputStream().use { i.copyTo(it, 1 shl 20) } }
            stamp.writeText(version)
        }
        out
    }

    override suspend fun mattingModel(): File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val out = File(context.filesDir, "models/seg/modnet.onnx")
            if (!out.exists() || out.length() == 0L) { out.parentFile?.mkdirs(); context.assets.open("models/seg/modnet.onnx").use { i -> out.outputStream().use { i.copyTo(it) } } }
            out
        }.getOrNull()
    }
    override fun createMatting(model: File, threads: Int): il.reelcut.app.ai.Matting = il.reelcut.app.ai.OnnxMatting(model, threads)

    override suspend fun demoVideo(): File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val out = File(context.cacheDir, "demo.mp4")
            if (!out.exists() || out.length() == 0L) context.assets.open("demo/demo.mp4").use { i -> out.outputStream().use { i.copyTo(it) } }
            out
        }.getOrNull()
    }

    override fun createFastEngine(dir: File, threads: Int): il.reelcut.app.asr.FastAsrEngine = il.reelcut.app.asr.OzenEngine(dir, threads)

    override fun openExternally(location: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(location), "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun share(location: String) {
        val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, Uri.parse(location)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "שיתוף ל-TikTok / Reels / Shorts").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
