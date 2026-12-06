package il.reelcut.app.media

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import il.reelcut.app.platform.VideoInfo
import java.io.File

object VideoProbe {

    fun probe(file: File): VideoInfo {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val swap = rot == 90 || rot == 270
            return VideoInfo(
                width = if (swap) h else w,
                height = if (swap) w else h,
                durationMs = dur,
                frameRate = readFrameRate(file),
                hasAudio = hasAudio,
            )
        } finally {
            r.release()
        }
    }

    private fun readFrameRate(file: File): Float {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { f -> if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE) } else null }
                ?: 30f
        } catch (e: Exception) {
            30f
        } finally {
            ex.release()
        }
    }

    /** Evenly spaced thumbnails for the timeline. */
    fun thumbnails(file: File, durationMs: Long, count: Int, heightPx: Int): List<Bitmap> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            (0 until count).mapNotNull { i ->
                val t = (durationMs * (i + 0.5) / count).toLong() * 1000
                val frame = r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@mapNotNull null
                val w = (frame.width.toFloat() / frame.height * heightPx).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(frame, w, heightPx, true).also { if (it != frame) frame.recycle() }
            }
        } catch (e: Exception) {
            emptyList()
        } finally {
            r.release()
        }
    }
}
