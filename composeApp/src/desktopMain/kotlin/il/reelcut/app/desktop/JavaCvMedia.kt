package il.reelcut.app.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import il.reelcut.app.media.GrowableFloats
import il.reelcut.app.platform.MediaIO
import il.reelcut.app.platform.NoAudioTrackException
import il.reelcut.app.platform.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.FFmpegLogCallback
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.image.BufferedImage
import java.io.File
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.imageio.ImageIO
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/** Desktop media I/O on FFmpeg (JavaCV): decoding, probing, thumbnails. */
object JavaCvMedia : MediaIO {

    init { runCatching { avutil.av_log_set_level(avutil.AV_LOG_ERROR); FFmpegLogCallback.set() } }

    /** Clockwise rotation (0/90/180/270) from the video's display matrix. */
    fun rotationOf(g: FFmpegFrameGrabber): Int {
        val ccw = runCatching { g.displayRotation }.getOrDefault(0.0)
        return (((-ccw).roundToInt() % 360) + 360) % 360 / 90 * 90
    }

    override suspend fun decodeAudioMono(file: File, sampleRate: Int, onProgress: (Float) -> Unit): FloatArray = withContext(Dispatchers.IO) {
        val g = FFmpegFrameGrabber(file)
        g.audioChannels = 1
        g.sampleRate = sampleRate
        g.sampleFormat = avutil.AV_SAMPLE_FMT_FLT
        try {
            g.start()
            if (g.audioChannels <= 0 || !g.hasAudio()) throw NoAudioTrackException()
            val total = g.lengthInTime.coerceAtLeast(1)
            val out = GrowableFloats(sampleRate * 30)
            while (true) {
                coroutineContext.ensureActive()
                val f = g.grabSamples() ?: break
                val buf = f.samples?.firstOrNull() ?: continue
                when (buf) {
                    is FloatBuffer -> while (buf.hasRemaining()) out.add(buf.get())
                    is ShortBuffer -> while (buf.hasRemaining()) out.add(buf.get() / 32768f)
                }
                onProgress((g.timestamp.toFloat() / total).coerceIn(0f, 1f))
            }
            onProgress(1f)
            out.toArray()
        } finally { runCatching { g.stop(); g.release() } }
    }

    override fun probe(file: File): VideoInfo {
        val g = FFmpegFrameGrabber(file)
        try {
            g.start()
            val rot = rotationOf(g)
            val swap = rot == 90 || rot == 270
            return VideoInfo(
                width = if (swap) g.imageHeight else g.imageWidth,
                height = if (swap) g.imageWidth else g.imageHeight,
                durationMs = g.lengthInTime / 1000,
                frameRate = g.frameRate.toFloat().takeIf { it in 1f..240f } ?: 30f,
                hasAudio = g.hasAudio(),
            )
        } finally { runCatching { g.stop(); g.release() } }
    }

    fun frameAt(file: File, ms: Long, targetHeight: Int): BufferedImage? {
        val g = FFmpegFrameGrabber(file)
        return try {
            g.start()
            val rot = rotationOf(g)
            g.timestamp = ms * 1000
            val frame = g.grabImage() ?: return null
            val img = Java2DFrameConverter().convert(frame) ?: return null
            val swap = rot % 180 != 0
            val srcW = if (swap) img.height else img.width
            val srcH = if (swap) img.width else img.height
            val h = targetHeight
            val w = (srcW.toFloat() / srcH * h).roundToInt().coerceAtLeast(1)
            ImageOps.fit(img, rot, w, h, type = BufferedImage.TYPE_INT_RGB)
        } catch (e: Exception) { null } finally { runCatching { g.stop(); g.release() } }
    }

    override fun thumbnails(file: File, durationMs: Long, count: Int, heightPx: Int): List<ImageBitmap> =
        (0 until count).mapNotNull { i -> frameAt(file, (durationMs * (i + 0.5) / count).toLong(), heightPx)?.toComposeImageBitmap() }

    override fun writeThumbnail(video: File, atMs: Long, out: File) {
        frameAt(video, atMs, 480)?.let { ImageIO.write(it, "jpg", out) }
    }

    override fun loadImage(file: File): ImageBitmap? = runCatching { ImageIO.read(file)?.toComposeImageBitmap() }.getOrNull()
}
