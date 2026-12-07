package il.reelcut.app.android

import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import il.reelcut.app.platform.Platform
import il.reelcut.app.whisper.WhisperLib

class ReelCutAndroid : Application() {
    companion object {
        const val EXPORT_CHANNEL = "export"
        @SuppressLint("StaticFieldLeak") lateinit var context: Context
            private set

        fun ensurePlatform(c: Context) {
            if (!::context.isInitialized) context = c.applicationContext
            if (!runCatching { Platform.services }.isSuccess) Platform.services = AndroidPlatform(context)
            il.reelcut.app.whisper.WhisperLoader.load = { System.loadLibrary("whisper_jni") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensurePlatform(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(EXPORT_CHANNEL, "ייצוא סרטונים", NotificationManager.IMPORTANCE_LOW)
        )
        Platform.services.scheduleDraftCleanup()
    }
}
