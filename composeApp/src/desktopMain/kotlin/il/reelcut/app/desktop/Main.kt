package il.reelcut.app.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.platform.Platform
import il.reelcut.app.ui.App
import il.reelcut.app.whisper.WhisperLib

fun main() {
    Platform.services = DesktopPlatform()
    il.reelcut.app.whisper.WhisperLoader.load = {
        val lib = DesktopPaths.whisperLibrary()
            ?: error("whisper_jni native library not found. Build it with: ./gradlew :composeApp:copyWhisperNative")
        System.load(lib.absolutePath)
    }
    Platform.services.scheduleDraftCleanup()
    application {
        val state = rememberWindowState(size = DpSize(1440.dp, 900.dp))
        Window(onCloseRequest = ::exitApplication, state = state, title = "רילקאט – עורך סרטונים קצרים") {
            window.minimumSize = java.awt.Dimension(900, 640)
            CompositionLocalProvider(LocalPlatformUi provides DesktopPlatformUi) { App() }
        }
    }
}
