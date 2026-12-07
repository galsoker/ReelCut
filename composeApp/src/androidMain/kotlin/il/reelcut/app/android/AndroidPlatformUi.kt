package il.reelcut.app.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.ui.PlayerView
import il.reelcut.app.R
import il.reelcut.app.platform.PlatformUi
import il.reelcut.app.platform.PreviewPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

object AndroidPlatformUi : PlatformUi {

    @Composable
    override fun VideoSurface(player: PreviewPlayer, modifier: Modifier) {
        AndroidView(
            factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view, null) as PlayerView).apply { this.player = (player as ExoPreviewPlayer).exo } },
            modifier = modifier,
        )
    }

    @Composable
    override fun rememberFilePicker(mimeTypes: List<String>, onPicked: (File?) -> Unit): () -> Unit {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val handle: (Uri?) -> Unit = { uri ->
            if (uri == null) onPicked(null) else scope.launch { onPicked(withContext(Dispatchers.IO) { copyToCache(context, uri) }) }
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { handle(it) }
        // Videos and pictures open the phone's own gallery app (Samsung Gallery, Google Photos…), like other video editors.
        val gallery = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            handle(if (r.resultCode == android.app.Activity.RESULT_OK) r.data?.data else null)
        }
        val visual = mimeTypes.all { it.startsWith("video/") || it.startsWith("image/") }
        return remember(launcher, gallery) {
            {
                val galleryIntent = if (!visual) null else {
                    val videos = mimeTypes.all { it.startsWith("video/") }
                    val images = mimeTypes.all { it.startsWith("image/") }
                    val store = when {
                        videos -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        images -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        else -> android.provider.MediaStore.Files.getContentUri("external")
                    }
                    android.content.Intent(android.content.Intent.ACTION_PICK, store).apply {
                        type = if (videos) "video/*" else if (images) "image/*" else "*/*"
                        if (!videos && !images) putExtra(android.content.Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                    }
                }
                // No resolveActivity(): on Android 11+ it needs <queries>; just try the gallery and fall back to Files.
                val opened = galleryIntent != null && runCatching { gallery.launch(galleryIntent) }.isSuccess
                if (!opened) launcher.launch(mimeTypes.toTypedArray())
            }
        }
    }

    private fun copyToCache(context: Context, uri: Uri): File? = runCatching {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "picked_${System.currentTimeMillis()}"
        val dir = File(context.cacheDir, "picked").apply { mkdirs() }
        val out = File(dir, name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_"))
        context.contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { i.copyTo(it, 1 shl 20) } }
        out
    }.getOrNull()

    @Composable
    override fun rememberTextSaver(onDone: (Boolean) -> Unit): (String, String, String) -> Unit {
        val context = LocalContext.current
        val pending = remember { arrayOfNulls<String>(1) }
        val mime = remember { arrayOf("text/plain") }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            val content = pending[0]
            if (uri == null || content == null) { onDone(false); return@rememberLauncherForActivityResult }
            val ok = runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(content.toByteArray()) } }.isSuccess
            onDone(ok)
        }
        return remember(launcher) { { name, m, content -> pending[0] = content; mime[0] = m; launcher.launch(name) } }
    }

    @Composable
    override fun rememberMicPermission(onGranted: () -> Unit): () -> Unit {
        val context = LocalContext.current
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) onGranted() }
        return remember(launcher) {
            {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onGranted()
                else launcher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    @Composable
    override fun rememberExportPermission(onDone: () -> Unit): () -> Unit {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }
        return remember(launcher) {
            {
                when {
                    Build.VERSION.SDK_INT >= 33 -> launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    Build.VERSION.SDK_INT < 29 -> launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    else -> onDone()
                }
            }
        }
    }

    @Composable
    override fun BackHandler(onBack: () -> Unit) = androidx.activity.compose.BackHandler(onBack = onBack)
}
