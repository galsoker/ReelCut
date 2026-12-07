package il.reelcut.app.desktop

import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.platform.AudioPreview
import il.reelcut.app.platform.PlatformServices
import il.reelcut.app.platform.PreviewPlayer
import il.reelcut.app.platform.VoiceRecorderService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.io.File

class DesktopPlatform : PlatformServices {
    override val isDesktop = true
    override val dataDir: File = DesktopPaths.dataDir
    override val cacheDir: File = DesktopPaths.cacheDir
    override val media = JavaCvMedia
    override val exporter = DesktopExporter
    override fun createPlayer(): PreviewPlayer = DesktopPreviewPlayer()
    override fun createRecorder(): VoiceRecorderService = DesktopRecorder()
    override fun createAudioPreview(): AudioPreview = DesktopAudioPreview()

    /** While the app runs: clean up at start and every hour. (When closed, the next start does it.) */
    override fun scheduleDraftCleanup() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            while (true) { runCatching { ProjectRepository().runCleanup(il.reelcut.app.drafts.OpenProject.id) }; delay(60 * 60 * 1000L) }
        }
    }

    override suspend fun fastModelDir(): File? = DesktopPaths.fastModelDir()
    override suspend fun mattingModel(): File? = DesktopPaths.fastModelDir()?.parentFile?.let { File(it, "seg/modnet.onnx") }?.takeIf { it.exists() }
    override fun createMatting(model: File, threads: Int): il.reelcut.app.ai.Matting = il.reelcut.app.ai.OnnxMatting(model, threads)
    override suspend fun demoVideo(): File? = DesktopPaths.fastModelDir()?.parentFile?.parentFile?.let { File(it, "demo/demo.mp4") }?.takeIf { it.exists() }
    override fun createFastEngine(dir: File, threads: Int): il.reelcut.app.asr.FastAsrEngine = il.reelcut.app.asr.OzenEngine(dir, threads)

    override fun openExternally(location: String) { runCatching { Desktop.getDesktop().open(File(location)) } }

    /** "Share" on desktop = show the file in its folder, ready to drag into TikTok/Instagram/YouTube. */
    override fun share(location: String) {
        val f = File(location)
        runCatching {
            when {
                DesktopPaths.isWindows -> ProcessBuilder("explorer.exe", "/select,", f.absolutePath).start()
                DesktopPaths.isMac -> ProcessBuilder("open", "-R", f.absolutePath).start()
                else -> Desktop.getDesktop().open(f.parentFile)
            }
        }
    }
}
