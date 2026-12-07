package il.reelcut.app.ai

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import il.reelcut.app.platform.Platform
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Finds the person in every frame (MODNet) and writes one mask per frame (PNG, alpha = person),
 * plus tiny frames for a blurred background. Runs once per video; the model is closed right after.
 */
object BackgroundRemover {
    const val FPS = 24f
    private const val MASK_SHORT = 360      // mask resolution (short side)
    private const val MODEL_SHORT = 288     // model input (short side, multiple of 32)

    suspend fun run(video: File, durationMs: Long, projectDir: File, onProgress: (String, Float) -> Unit): Triple<String, String, Int> {
        val model = Platform.services.mattingModel() ?: error("מודל הסרת הרקע חסר בגרסה הזו")
        val id = System.currentTimeMillis()
        val tmp = File(projectDir, "bg_tmp_$id").apply { mkdirs() }
        val masks = "bg/masks_$id"; val blur = "bg/blur_$id"
        val maskDir = File(projectDir, masks).apply { mkdirs() }
        val blurDir = File(projectDir, blur).apply { mkdirs() }
        onProgress("מחלץ פריימים…", 0f)
        val n = Platform.services.media.extractFrames(video, durationMs, FPS, MASK_SHORT, tmp) { f -> onProgress("מחלץ פריימים…", 0.25f * f) }
        val cores = Runtime.getRuntime().availableProcessors()
        val engine = Platform.services.createMatting(model, (cores / 2).coerceIn(2, 6))
        try {
            for (i in 0 until n) {
                coroutineContext.ensureActive()
                val f = File(tmp, "f_%05d.jpg".format(i))
                val img = Platform.services.media.loadImage(f) ?: continue
                val (mask, tiny) = process(engine, img)
                Platform.services.media.writePng(mask.first, mask.second, mask.third, File(maskDir, "f_%05d.png".format(i)))
                Platform.services.media.writePng(tiny.first, tiny.second, tiny.third, File(blurDir, "f_%05d.png".format(i)))
                f.delete()
                onProgress("מזהה את הדמות… ${i + 1}/$n", 0.25f + 0.75f * (i + 1) / n)
            }
        } finally { engine.close(); tmp.deleteRecursively() }
        return Triple(masks, blur, n)
    }

    /** @return (mask ARGB, w, h) and a 36-px-wide copy of the frame for the blurred background */
    private fun process(engine: Matting, img: ImageBitmap): Pair<Triple<IntArray, Int, Int>, Triple<IntArray, Int, Int>> {
        val w = img.width; val h = img.height
        val px = img.toPixelMap()
        // model input: short side 288, both sides multiples of 32
        val scale = MODEL_SHORT.toFloat() / minOf(w, h)
        val mw = ((w * scale / 32).toInt().coerceAtLeast(1)) * 32
        val mh = ((h * scale / 32).toInt().coerceAtLeast(1)) * 32
        val chw = FloatArray(3 * mw * mh)
        for (y in 0 until mh) for (x in 0 until mw) {
            val c = px[(x * w / mw).coerceAtMost(w - 1), (y * h / mh).coerceAtMost(h - 1)]
            val o = y * mw + x
            chw[o] = c.red * 2f - 1f; chw[mw * mh + o] = c.green * 2f - 1f; chw[2 * mw * mh + o] = c.blue * 2f - 1f
        }
        val a = engine.alpha(chw, mw, mh)
        // mask at frame size (bilinear), alpha channel = person
        val mask = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val fx = (x + 0.5f) * mw / w - 0.5f; val fy = (y + 0.5f) * mh / h - 0.5f
            val x0 = fx.toInt().coerceIn(0, mw - 1); val y0 = fy.toInt().coerceIn(0, mh - 1)
            val x1 = (x0 + 1).coerceAtMost(mw - 1); val y1 = (y0 + 1).coerceAtMost(mh - 1)
            val tx = (fx - x0).coerceIn(0f, 1f); val ty = (fy - y0).coerceIn(0f, 1f)
            val v = (a[y0 * mw + x0] * (1 - tx) + a[y0 * mw + x1] * tx) * (1 - ty) + (a[y1 * mw + x0] * (1 - tx) + a[y1 * mw + x1] * tx) * ty
            val al = (v.coerceIn(0f, 1f) * 255).toInt()
            mask[y * w + x] = (al shl 24) or 0xFFFFFF
        }
        // tiny frame (heavily downscaled = blurred when stretched)
        val tw = 36; val th = (36f * h / w).toInt().coerceAtLeast(2)
        val tiny = IntArray(tw * th)
        for (y in 0 until th) for (x in 0 until tw) {
            var r = 0f; var g = 0f; var b = 0f; var cnt = 0
            val sx0 = x * w / tw; val sx1 = ((x + 1) * w / tw).coerceAtMost(w); val sy0 = y * h / th; val sy1 = ((y + 1) * h / th).coerceAtMost(h)
            var yy = sy0
            while (yy < sy1) { var xx = sx0; while (xx < sx1) { val c = px[xx, yy]; r += c.red; g += c.green; b += c.blue; cnt++; xx += 2 }; yy += 2 }
            cnt = cnt.coerceAtLeast(1)
            tiny[y * tw + x] = (0xFF shl 24) or ((r / cnt * 255).toInt() shl 16) or ((g / cnt * 255).toInt() shl 8) or (b / cnt * 255).toInt()
        }
        return Triple(mask, w, h) to Triple(tiny, tw, th)
    }
}
