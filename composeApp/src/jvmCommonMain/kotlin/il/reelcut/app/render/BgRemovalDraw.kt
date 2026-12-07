package il.reelcut.app.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.model.BgMode
import il.reelcut.app.model.Project
import il.reelcut.app.platform.Platform
import java.io.File

/**
 * Background replacement as an overlay: the new background is drawn everywhere except where the person is
 * (mask with BlendMode.DstOut), so the real video shows through only on the person. Works the same in the
 * preview and in both exporters.
 */
object BgRemovalDraw {
    private val repo by lazy { ProjectRepository() }
    private val cache = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 8
    }

    fun frameIndex(project: Project, sourceMs: Long): Int? {
        val b = project.bgRemoval ?: return null
        return ((sourceMs * b.fps / 1000f).toInt()).coerceIn(0, b.frameCount - 1)
    }

    @Synchronized
    private fun load(f: File): ImageBitmap? {
        cache[f.path]?.let { return it }
        val img = runCatching { Platform.services.media.loadImage(f) }.getOrNull() ?: return null
        cache[f.path] = img
        return img
    }

    fun draw(scope: DrawScope, project: Project, sourceMs: Long, outputMs: Long) {
        val b = project.bgRemoval ?: return
        val idx = frameIndex(project, sourceMs) ?: return
        val dir = repo.projectDir(project.id)
        val mask = load(File(File(dir, b.masksDir), "f_%05d.png".format(idx))) ?: return
        with(scope) {
            val w = size.width; val h = size.height
            drawIntoCanvas { canvas ->
                canvas.saveLayer(Rect(0f, 0f, w, h), Paint())
                when (b.mode) {
                    BgMode.COLOR -> drawRect(Color(b.color))
                    BgMode.BLUR -> b.blurDir?.let { load(File(File(dir, it), "f_%05d.png".format(idx))) }?.let { t ->
                        drawImage(t, srcOffset = IntOffset.Zero, srcSize = IntSize(t.width, t.height), dstSize = IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.High)
                    } ?: drawRect(Color(b.color))
                    BgMode.IMAGE -> b.imageFile?.let { load(File(dir, it)) }?.let { img ->
                        val s = maxOf(w / img.width, h / img.height)
                        val sw = (w / s).toInt().coerceAtMost(img.width); val sh = (h / s).toInt().coerceAtMost(img.height)
                        drawImage(img, IntOffset((img.width - sw) / 2, (img.height - sh) / 2), IntSize(sw, sh), dstSize = IntSize(w.toInt(), h.toInt()))
                    } ?: drawRect(Color(b.color))
                }
                // cut the person out of the new background (zoomed like the video: punch-ins, slow zoom)
                val z = il.reelcut.app.engine.ExportMath.zoom(project, outputMs)
                val dw = (w * z).toInt(); val dh = (h * z).toInt()
                drawImage(mask, srcOffset = IntOffset.Zero, srcSize = IntSize(mask.width, mask.height),
                    dstOffset = IntOffset(((w - dw) / 2).toInt(), ((h - dh) / 2).toInt()), dstSize = IntSize(dw, dh),
                    filterQuality = FilterQuality.High, blendMode = BlendMode.DstOut)
                canvas.restore()
            }
        }
    }
}
