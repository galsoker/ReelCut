package il.reelcut.app.render

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.engine.CutMath
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.model.Project
import il.reelcut.app.platform.Platform
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Smooth cut: for a short moment after each cut, the last frame of the outgoing clip fades out over the
 * incoming one. A hard jump in the middle of a pan becomes a soft blend. Drawn by the shared overlay
 * renderer, so preview and export look the same.
 */
object CutFrames {
    private val repo by lazy { ProjectRepository() }
    private val cache = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 6
    }

    fun enabled(project: Project) = project.motion.smoothCuts && project.bgRemoval == null && project.segments.size > 1

    private fun file(project: Project, sourceEndMs: Long) =
        File(File(repo.projectDir(project.id), "cutfx"), "c_$sourceEndMs.jpg")

    /** Extracts the outgoing frame of every real cut that has none yet. Safe to call repeatedly. */
    suspend fun prepare(project: Project) {
        if (!enabled(project)) return
        val video = repo.videoFile(project)
        val frameMs = 1000f / project.frameRate.coerceIn(1f, 240f)
        for (c in CutMath.cuts(project.segments)) {
            currentCoroutineContext().ensureActive()
            val f = file(project, c.prevSourceEndMs)
            if (f.exists() && f.length() > 0) continue
            f.parentFile.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            runCatching {
                Platform.services.media.writeFrame(video, (c.prevSourceEndMs - frameMs * 0.6f).toLong().coerceAtLeast(0), 720, tmp)
                if (tmp.length() > 0) tmp.renameTo(f)
            }
        }
    }

    /** The cut being dissolved at [outputMs] and the outgoing frame's opacity (eased 1 → 0). */
    fun active(project: Project, outputMs: Long): Pair<CutMath.Cut, Float>? {
        if (!enabled(project)) return null
        val c = CutMath.cuts(project.segments).lastOrNull { it.outputMs <= outputMs } ?: return null
        val x = (outputMs - c.outputMs).toFloat() / CutMath.DISSOLVE_MS
        if (x >= 1f) return null
        val a = 1f - x * x * (3 - 2 * x) // smoothstep
        return c to a
    }

    @Synchronized
    private fun frame(project: Project, sourceEndMs: Long): ImageBitmap? {
        val f = file(project, sourceEndMs)
        cache[f.path]?.let { return it }
        if (!f.exists()) return null
        val img = runCatching { Platform.services.media.loadImage(f) }.getOrNull() ?: return null
        cache[f.path] = img
        return img
    }

    fun stateKey(project: Project, outputMs: Long): String? =
        active(project, outputMs)?.let { (c, a) -> "x${c.index}:${(a * 40).toInt()}" }

    fun draw(scope: DrawScope, project: Project, outputMs: Long) {
        val (c, alpha) = active(project, outputMs) ?: return
        val img = frame(project, c.prevSourceEndMs) ?: return
        // Same framing the outgoing clip had (its punch-in / slow zoom at its last moment).
        val z = ExportMath.zoom(project, (c.outputMs - 1).coerceAtLeast(0))
        with(scope) {
            val w = size.width; val h = size.height
            val k = maxOf(w / img.width, h / img.height)
            val sw = (w / k).toInt().coerceAtMost(img.width); val sh = (h / k).toInt().coerceAtMost(img.height)
            scale(z) {
                drawImage(img, srcOffset = IntOffset((img.width - sw) / 2, (img.height - sh) / 2), srcSize = IntSize(sw, sh),
                    dstOffset = IntOffset.Zero, dstSize = IntSize(w.toInt(), h.toInt()), alpha = alpha)
            }
        }
    }
}
