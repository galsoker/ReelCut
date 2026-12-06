package il.reelcut.app.export

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import il.reelcut.app.android.MainActivity
import il.reelcut.app.android.ReelCutAndroid
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.platform.ExportResolution
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.platform.ExportState
import il.reelcut.app.platform.ExportStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Runs the export as a foreground service: it continues if the user leaves the app or locks the screen,
 * shows progress in a notification, and does not get killed by the system mid-export.
 */
class ExportService : LifecycleService() {

    companion object {
        private const val EXTRA_PROJECT = "project"
        private const val EXTRA_RES = "res"
        private const val EXTRA_FPS30 = "fps30"
        private const val EXTRA_SRT = "srt"
        private const val ACTION_CANCEL = "il.reelcut.app.CANCEL_EXPORT"
        private const val NOTIF_ID = 42

        fun start(context: Context, projectId: String, settings: ExportSettings) {
            val i = Intent(context, ExportService::class.java)
                .putExtra(EXTRA_PROJECT, projectId)
                .putExtra(EXTRA_RES, settings.resolution.ordinal)
                .putExtra(EXTRA_FPS30, settings.cap30fps)
                .putExtra(EXTRA_SRT, settings.alsoSrt)
            ContextCompat.startForegroundService(context, i)
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, ExportService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private var job: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            job?.cancel()
            return START_NOT_STICKY
        }
        val projectId = intent?.getStringExtra(EXTRA_PROJECT) ?: run { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive == true) return START_NOT_STICKY
        val settings = ExportSettings(
            resolution = ExportResolution.entries[intent.getIntExtra(EXTRA_RES, 1)],
            cap30fps = intent.getBooleanExtra(EXTRA_FPS30, false),
            alsoSrt = intent.getBooleanExtra(EXTRA_SRT, false),
        )
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification("מתחיל ייצוא…", 0f), type)

        job = lifecycleScope.launch {
            ExportState.set(ExportStatus.Running(projectId, "מתחיל…", 0f))
            try {
                ReelCutAndroid.ensurePlatform(this@ExportService)
                val project = ProjectRepository().load(projectId) ?: error("הפרויקט לא נמצא")
                var lastNotified = -1
                val uri = ExportEngine.export(this@ExportService, project, settings) { stage, p ->
                    ExportState.set(ExportStatus.Running(projectId, stage, p))
                    val pct = (p * 100).toInt()
                    if (pct != lastNotified) { lastNotified = pct; notify(notification(stage, p)) }
                }
                if (settings.alsoSrt && project.captions.isNotEmpty()) runCatching { SrtSaver.saveNextToVideo(this@ExportService, project) }
                ExportState.set(ExportStatus.Done(projectId, uri.toString(), "Movies/ReelCut"))
            } catch (e: CancellationException) {
                ExportState.reset()
            } catch (e: Exception) {
                ExportState.set(ExportStatus.Failed(projectId, e.message ?: "שגיאה לא ידועה"))
            } finally {
                ServiceCompat.stopForeground(this@ExportService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notify(n: Notification) {
        runCatching { NotificationManagerCompat.from(this).notify(NOTIF_ID, n) } // no-op if permission denied
    }

    private fun notification(text: String, progress: Float): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 1, Intent(this, ExportService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, ReelCutAndroid.EXPORT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("מייצא סרטון")
            .setContentText(text)
            .setProgress(100, (progress * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "ביטול", cancel)
            .build()
    }
}
