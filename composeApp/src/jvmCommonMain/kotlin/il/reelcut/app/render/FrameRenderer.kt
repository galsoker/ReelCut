package il.reelcut.app.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.model.Project

/**
 * Renders the overlay (captions + text layers) of one exported frame into a transparent bitmap,
 * with the same renderer as the preview. Re-uses the previous bitmap when nothing changed.
 */
class FrameRenderer(private val project: Project, val width: Int, val height: Int) {
    private val renderer = OverlayRenderer()
    private val measurer = TextMeasurer(platformFontResolver(), Density(1f), LayoutDirection.Ltr)
    private val mapper = TimeMapper(project.segments)
    private var lastKey: String? = null
    private var last: ImageBitmap? = null

    val hasContent: Boolean = (project.captionsEnabled && project.captions.isNotEmpty()) || project.textLayers.isNotEmpty() || project.bRolls.isNotEmpty() || project.bgRemoval != null || CutFrames.enabled(project)

    /** @return the overlay and whether it is a new picture since the previous call. */
    fun render(outputMs: Long): Pair<ImageBitmap, Boolean> {
        val srcMs = mapper.outputToSource(outputMs)
        val key = renderer.stateKey(project, outputMs, srcMs)
        val prev = last
        if (prev != null && key == lastKey) return prev to false
        val bmp = ImageBitmap(width, height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bmp), Size(width.toFloat(), height.toFloat())) {
            renderer.draw(this, measurer, project, outputMs, srcMs)
        }
        lastKey = key; last = bmp
        return bmp to true
    }
}
