package il.reelcut.app.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ReelCutAndroid.ensurePlatform(this)
        enableEdgeToEdge()
        if (intent?.getBooleanExtra("reelcut_selftest", false) == true) SelfTest.run(this)
        setContent {
            CompositionLocalProvider(LocalPlatformUi provides AndroidPlatformUi) {
                Box(Modifier.fillMaxSize().systemBarsPadding()) { App() }
            }
        }
    }
}
