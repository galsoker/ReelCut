package il.reelcut.app.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import il.reelcut.app.platform.PlatformUi
import il.reelcut.app.platform.PreviewPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

object DesktopPlatformUi : PlatformUi {

    @Composable
    override fun VideoSurface(player: PreviewPlayer, modifier: Modifier) {
        val frame by (player as DesktopPreviewPlayer).frame.collectAsState()
        Box(modifier.background(Color.Black)) {
            frame?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds) }
        }
    }

    private fun extensionsFor(mimes: List<String>): List<String> = mimes.flatMap { m ->
        when {
            m.startsWith("video") -> listOf("mp4", "mov", "m4v", "mkv", "webm", "avi")
            m.startsWith("audio") -> listOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus")
            m.contains("subrip") || m.contains("vtt") || m.startsWith("text") -> listOf("srt", "vtt")
            else -> emptyList()
        }
    }.distinct()

    @Composable
    override fun rememberFilePicker(mimeTypes: List<String>, onPicked: (File?) -> Unit): () -> Unit {
        val scope = rememberCoroutineScope()
        return remember(mimeTypes) {
            {
                scope.launch {
                    val exts = extensionsFor(mimeTypes)
                    val file = withContext(Dispatchers.IO) {
                        val d = FileDialog(null as Frame?, "בחירת קובץ", FileDialog.LOAD)
                        if (exts.isNotEmpty()) d.setFilenameFilter { _, name -> exts.any { name.lowercase().endsWith(".$it") } }
                        d.isVisible = true
                        d.file?.let { File(d.directory, it) }
                    }
                    onPicked(file)
                }
            }
        }
    }

    @Composable
    override fun rememberTextSaver(onDone: (Boolean) -> Unit): (String, String, String) -> Unit {
        val scope = rememberCoroutineScope()
        return remember {
            { name, _, content ->
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        val d = FileDialog(null as Frame?, "שמירה", FileDialog.SAVE)
                        d.file = name
                        d.isVisible = true
                        val f = d.file?.let { File(d.directory, it) } ?: return@withContext false
                        runCatching { f.writeText(content) }.isSuccess
                    }
                    onDone(ok)
                }
            }
        }
    }

    @Composable override fun rememberMicPermission(onGranted: () -> Unit): () -> Unit = remember { { onGranted() } }
    @Composable override fun rememberExportPermission(onDone: () -> Unit): () -> Unit = remember { { onDone() } }
    @Composable override fun BackHandler(onBack: () -> Unit) {}
}
