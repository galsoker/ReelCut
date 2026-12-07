package il.reelcut.app.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.TextureOverlay
import com.google.common.collect.ImmutableList
import il.reelcut.app.model.ColorFilters
import il.reelcut.app.model.Project
import androidx.compose.ui.graphics.asAndroidBitmap
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.render.FrameRenderer

/**
 * Converts frame timestamps of one clip to output time.
 * Transformer normally gives timestamps that are already continuous over the whole sequence; if a device/version
 * gives clip-relative timestamps instead, the first frame reveals it and the clip offset is added automatically.
 */
class ItemClock(private val itemOffsetMs: Long) {
    private var addMs: Long? = null
    fun outputMs(presentationTimeUs: Long): Long {
        val ms = presentationTimeUs / 1000
        val add = addMs ?: (if (itemOffsetMs > 0 && ms < itemOffsetMs / 2) itemOffsetMs else 0L).also { addMs = it }
        return ms + add
    }
}

/** Draws captions + text layers onto each exported frame, with the shared Compose renderer. */
@OptIn(UnstableApi::class)
class ExportOverlay(private val frames: FrameRenderer, private val clock: ItemClock) : BitmapOverlay() {
    private var last: Bitmap? = null
    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val (img, changed) = frames.render(clock.outputMs(presentationTimeUs))
        // BitmapOverlay re-uploads the texture only when the Bitmap object changes.
        if (changed || last == null) last = img.asAndroidBitmap()
        return last!!
    }
}

@OptIn(UnstableApi::class)
object ExportEffects {

    fun colorEffects(f: ColorFilters): List<Effect> = buildList {
        if (f.brightness != 0f) add(Brightness(f.brightness.coerceIn(-1f, 1f)))
        if (f.contrast != 0f) add(Contrast(f.contrast.coerceIn(-1f, 1f)))
        if (f.saturation != 0f) add(HslAdjustment.Builder().adjustSaturation(f.saturation.coerceIn(-100f, 100f)).build())
        if (f.enhanced) add(EnhanceEffect(f.sharpen, f.denoise, f.lowLight))
    }

    fun forItem(
        context: Context,
        project: Project,
        mapper: TimeMapper,
        itemOffsetMs: Long,
        outW: Int,
        outH: Int,
        capFps30: Boolean,
    ): List<Effect> {
        val clock = ItemClock(itemOffsetMs)
        val total = mapper.outputDurationMs.coerceAtLeast(1)
        return buildList {
            if (capFps30 && project.frameRate > 31f) add(FrameDropEffect.createDefaultFrameDropEffect(30f))
            addAll(colorEffects(project.filters))
            if (ExportMath.anyZoom(project)) {
                // slow zoom and per-clip punch-ins (scale about the centre, edges cropped)
                add(MatrixTransformation { pts ->
                    val s = ExportMath.zoom(project, clock.outputMs(pts), total)
                    Matrix().apply { setScale(s, s) }
                })
            }
            add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT))
            val hasOverlay = (project.captionsEnabled && project.captions.isNotEmpty()) || project.textLayers.isNotEmpty() || project.bRolls.isNotEmpty() || project.bgRemoval != null || il.reelcut.app.render.CutFrames.enabled(project)
            if (hasOverlay) {
                add(OverlayEffect(ImmutableList.of<TextureOverlay>(ExportOverlay(FrameRenderer(project, outW, outH), clock))))
            }
            if (project.motion.fadeIn || project.motion.fadeOut) {
                add(RgbMatrix { pts, _ ->
                    val f = ExportMath.fadeFactor(project, clock.outputMs(pts), total)
                    floatArrayOf(f, 0f, 0f, 0f, 0f, f, 0f, 0f, 0f, 0f, f, 0f, 0f, 0f, 0f, 1f)
                })
            }
        }
    }
}
