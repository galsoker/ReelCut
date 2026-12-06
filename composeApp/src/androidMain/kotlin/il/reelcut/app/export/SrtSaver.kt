package il.reelcut.app.export

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.model.Project
import il.reelcut.app.subtitles.SubtitleIO
import java.io.File

/** Saves the captions as .srt in Downloads/ReelCut, next to the export (for YouTube / Meta uploads). */
object SrtSaver {
    fun saveNextToVideo(context: Context, project: Project) {
        val srt = SubtitleIO.toSrt(SubtitleIO.cuesFor(project.captions, TimeMapper(project.segments)))
        val name = "ReelCut_${System.currentTimeMillis()}.srt"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ReelCut")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { it.write(srt.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ReelCut").apply { mkdirs() }
            File(dir, name).writeText(srt)
        }
    }
}
