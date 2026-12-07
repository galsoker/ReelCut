package il.reelcut.app.drafts

import androidx.compose.ui.graphics.ImageBitmap
import il.reelcut.app.model.Project
import il.reelcut.app.model.Segment
import il.reelcut.app.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local drafts, same code on every platform. Each project lives in its own folder:
 * project.json + a copy of the source video + voiceover/music WAVs + thumbnail. Nothing leaves the device.
 */
class ProjectRepository(private val root: File = File(Platform.services.dataDir, "projects")) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val settingsFile = File(root.parentFile, "settings.json")

    init { root.mkdirs() }

    fun projectDir(id: String) = File(root, id).apply { mkdirs() }
    fun videoFile(p: Project) = File(projectDir(p.id), p.videoFileName)
    fun thumbnailFile(id: String) = File(projectDir(id), "thumb.jpg")

    suspend fun list(): List<Project> = withContext(Dispatchers.IO) {
        root.listFiles()?.mapNotNull { dir -> runCatching { read(File(dir, "project.json")) }.getOrNull() }
            ?.sortedByDescending { it.updatedAt } ?: emptyList()
    }

    suspend fun load(id: String): Project? = withContext(Dispatchers.IO) {
        runCatching { read(File(projectDir(id), "project.json")) }.getOrNull()
    }

    private fun read(f: File): Project = json.decodeFromString(Project.serializer(), f.readText())

    suspend fun save(p: Project, touch: Boolean = true) = withContext(Dispatchers.IO) {
        val dir = projectDir(p.id)
        val tmp = File(dir, "project.json.tmp")
        tmp.writeText(json.encodeToString(Project.serializer(), if (touch) p.copy(updatedAt = System.currentTimeMillis()) else p))
        val target = File(dir, "project.json")
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) } // Windows can't rename over a file
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) { File(root, id).deleteRecursively() }

    suspend fun setLocked(id: String, locked: Boolean) {
        load(id)?.let { save(it.copy(locked = locked), touch = false) }
    }

    /** Copies a video into a new project folder and creates the project. */
    suspend fun create(source: File, onProgress: (Float) -> Unit): Project = withContext(Dispatchers.IO) {
        val name = SimpleDateFormat("dd.MM.yy HH:mm", Locale("he")).format(Date())
        val ext = source.extension.ifBlank { "mp4" }.lowercase()
        val draft = Project(name = "סרטון $name", videoFileName = "source.$ext", videoWidth = 1080, videoHeight = 1920, sourceDurationMs = 0, segments = emptyList())
        val target = File(projectDir(draft.id), draft.videoFileName)
        val total = source.length().coerceAtLeast(1)
        source.inputStream().use { input -> target.outputStream().use { out ->
            val buf = ByteArray(1 shl 20); var copied = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); copied += n; onProgress(copied.toFloat() / total) }
        } }
        val info = Platform.services.media.probe(target)
        val project = draft.copy(
            videoWidth = info.width, videoHeight = info.height, sourceDurationMs = info.durationMs, frameRate = info.frameRate,
            segments = listOf(Segment(sourceStartMs = 0, sourceEndMs = info.durationMs)),
        )
        runCatching { Platform.services.media.writeThumbnail(target, info.durationMs / 3, thumbnailFile(project.id)) }
        save(project)
        project
    }

    fun loadThumbnail(id: String): ImageBitmap? = thumbnailFile(id).takeIf { it.exists() }?.let { Platform.services.media.loadImage(it) }

    fun sizeOf(id: String): Long = File(root, id).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ------------------------------------------------------------------ 48-hour cleanup

    @Serializable
    data class Settings(
        val autoCleanup: Boolean = true,
        val countFrom: DraftJanitor.CountFrom = DraftJanitor.CountFrom.LAST_EDIT,
        val freedBytesTotal: Long = 0,
        val deletedCount: Int = 0,
        /** The 3-step editor tour was shown. */
        val tourDone: Boolean = false,
        /** The user's own Google Gemini API key (optional, stays on this device). */
        val geminiKey: String = "",
        val geminiModel: String = "",
    )

    fun settings(): Settings = runCatching { json.decodeFromString(Settings.serializer(), settingsFile.readText()) }.getOrDefault(Settings())
    fun saveSettings(s: Settings) { settingsFile.writeText(json.encodeToString(Settings.serializer(), s)) }

    fun info(p: Project) = DraftJanitor.DraftInfo(p.id, p.createdAt, p.updatedAt, p.locked, sizeOf(p.id))

    /** Deletes expired, unlocked drafts. Returns how many bytes were freed. */
    suspend fun runCleanup(openProjectId: String? = null, now: Long = System.currentTimeMillis()): Long {
        val s = settings()
        if (!s.autoCleanup) return 0
        val expired = DraftJanitor.toDelete(list().map { info(it) }, now, s.countFrom, openProjectId)
        if (expired.isEmpty()) return 0
        val freed = expired.sumOf { it.sizeBytes }
        expired.forEach { delete(it.id) }
        saveSettings(s.copy(freedBytesTotal = s.freedBytesTotal + freed, deletedCount = s.deletedCount + expired.size))
        return freed
    }
}
