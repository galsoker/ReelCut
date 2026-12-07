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
        // Light UI: dark status/navigation bar icons.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.BLACK),
            navigationBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.BLACK),
        )
        if (intent?.getBooleanExtra("reelcut_selftest", false) == true) SelfTest.run(this)
        setContent {
            CompositionLocalProvider(LocalPlatformUi provides AndroidPlatformUi) {
                Box(Modifier.fillMaxSize().systemBarsPadding()) { App() }
            }
        }
    }
}
