package il.reelcut.app.render

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.model.BRoll
import il.reelcut.app.model.Project
import il.reelcut.app.platform.Platform
import java.io.File

/** Frames of B-roll cutaways: which frame plays when, a small cache, and drawing it full-frame (cover). */
object BRollFrames {
    private val repo by lazy { ProjectRepository() }
    private val cache = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 12
    }

    fun active(project: Project, outputMs: Long): Pair<BRoll, Int>? {
        val b = project.bRolls.firstOrNull { outputMs >= it.startMs && outputMs < it.startMs + it.durationMs } ?: return null
        val idx = (((outputMs - b.startMs) * b.fps / 1000f).toInt()).coerceIn(0, b.frameCount - 1)
        return b to idx
    }

    fun file(project: Project, b: BRoll, idx: Int) = File(File(repo.projectDir(project.id), b.framesDir), "f_%05d.jpg".format(idx))

    @Synchronized
    fun frame(project: Project, b: BRoll, idx: Int): ImageBitmap? {
        val f = file(project, b, idx)
        cache[f.path]?.let { return it }
        val img = runCatching { Platform.services.media.loadImage(f) }.getOrNull() ?: return null
        cache[f.path] = img
        return img
    }

    /** Draws the cutaway frame covering the whole picture (centre crop). */
    fun draw(scope: DrawScope, project: Project, outputMs: Long) {
        val (b, idx) = active(project, outputMs) ?: return
        val img = frame(project, b, idx) ?: return
        with(scope) {
            val w = size.width; val h = size.height
            val scale = maxOf(w / img.width, h / img.height)
            val sw = (w / scale).toInt().coerceAtMost(img.width); val sh = (h / scale).toInt().coerceAtMost(img.height)
            drawImage(img, srcOffset = IntOffset((img.width - sw) / 2, (img.height - sh) / 2), srcSize = IntSize(sw, sh),
                dstOffset = IntOffset.Zero, dstSize = IntSize(w.toInt(), h.toInt()))
        }
    }
}
