package il.reelcut.app.android

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.platform.Platform

/** Deletes unlocked drafts older than 48 hours, in the background. */
class DraftCleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ReelCutAndroid.ensurePlatform(applicationContext)
        ProjectRepository(java.io.File(Platform.services.dataDir, "projects")).runCleanup(il.reelcut.app.drafts.OpenProject.id)
        return Result.success()
    }
}
