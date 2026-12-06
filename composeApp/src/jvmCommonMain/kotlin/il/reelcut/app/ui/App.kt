package il.reelcut.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import il.reelcut.app.platform.Platform
import il.reelcut.app.render.AppFonts
import il.reelcut.app.ui.editor.EditorScreen
import il.reelcut.app.ui.home.HomeScreen
import il.reelcut.app.ui.theme.Bg
import il.reelcut.app.ui.theme.ReelCutTheme
import il.reelcut.app.whisper.ModelManager
import java.io.File

object AppModels {
    val manager: ModelManager by lazy { ModelManager(File(Platform.services.dataDir, "models")) }
}

/** Shared root of the app on Android and desktop. */
@Composable
fun App() {
    var fontsReady by remember { mutableStateOf(AppFonts.loaded) }
    LaunchedEffect(Unit) { AppFonts.load(); fontsReady = true }
    if (!fontsReady) {
        Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    ReelCutTheme {
        var openProject by rememberSaveable { mutableStateOf<String?>(null) }
        Box(Modifier.fillMaxSize().background(Bg)) {
            val id = openProject
            if (id == null) HomeScreen(onOpen = { openProject = it })
            else EditorScreen(projectId = id, onBack = { openProject = null })
        }
    }
}
