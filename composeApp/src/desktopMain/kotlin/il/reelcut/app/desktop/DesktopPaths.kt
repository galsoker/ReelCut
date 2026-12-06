package il.reelcut.app.desktop

import java.io.File

object DesktopPaths {
    private val os = System.getProperty("os.name").lowercase()
    val isWindows = os.contains("win")
    val isMac = os.contains("mac")
    private val home = File(System.getProperty("user.home"))

    /** Windows: %APPDATA%\ReelCut, macOS: ~/Library/Application Support/ReelCut, Linux: ~/.local/share/reelcut */
    val dataDir: File = when {
        isWindows -> File(System.getenv("APPDATA") ?: home.path, "ReelCut")
        isMac -> File(home, "Library/Application Support/ReelCut")
        else -> File(System.getenv("XDG_DATA_HOME") ?: File(home, ".local/share").path, "reelcut")
    }.apply { mkdirs() }

    val cacheDir: File = File(dataDir, "cache").apply { mkdirs() }

    /** Exports go to Videos/ReelCut (Movies/ReelCut on macOS). */
    val exportDir: File get() = File(home, if (isMac) "Movies/ReelCut" else "Videos/ReelCut").apply { mkdirs() }

    /** whisper_jni native library shipped in the app's resources folder (see composeApp/build.gradle.kts). */
    fun whisperLibrary(): File? {
        val name = when { isWindows -> "whisper_jni.dll"; isMac -> "libwhisper_jni.dylib"; else -> "libwhisper_jni.so" }
        val dirs = listOfNotNull(
            System.getProperty("compose.application.resources.dir")?.let { File(it) },
            File("desktopResources/${if (isWindows) "windows" else if (isMac) "macos" else "linux"}"),
            File("composeApp/desktopResources/${if (isWindows) "windows" else if (isMac) "macos" else "linux"}"),
        )
        return dirs.map { File(it, name) }.firstOrNull { it.exists() }
    }

    fun builtInModel(): File? = listOfNotNull(
        System.getProperty("compose.application.resources.dir")?.let { File(it, "models") },
        File("desktopResources/common/models"), File("composeApp/desktopResources/common/models"),
    ).map { File(it, "ggml-ozen-v1-q8_0.bin") }.firstOrNull { it.exists() && it.length() > 1_000_000 }
}
