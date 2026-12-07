package il.reelcut.app.desktop

import il.reelcut.app.model.ColorFilters
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import kotlin.math.roundToInt

/** Software video effects for desktop preview and export (same math as Media3's GL effects, closely). */
object ImageOps {

    /** Draws [src] rotated (0/90/180/270) and scaled to fill [w]×[h], with an optional center zoom. */
    fun fit(src: BufferedImage, rotation: Int, w: Int, h: Int, zoom: Float = 1f, type: Int = BufferedImage.TYPE_3BYTE_BGR): BufferedImage {
        val out = BufferedImage(w, h, type)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.translate(w / 2.0, h / 2.0)
        g.scale(zoom.toDouble(), zoom.toDouble())
        g.rotate(Math.toRadians(rotation.toDouble()))
        val (dw, dh) = if (rotation % 180 == 0) w to h else h to w
        g.drawImage(src, -dw / 2, -dh / 2, dw, dh, null)
        g.dispose()
        return out
    }

    /** Brightness / contrast / saturation, and fade-to-black, in place on a TYPE_3BYTE_BGR image. */
    fun applyColor(img: BufferedImage, f: ColorFilters, fade: Float) {
        if (f.enhanced) enhance(img, f)
        if (f.brightness == 0f && f.contrast == 0f && f.saturation == 0f && fade >= 1f) return
        val data = (img.raster.dataBuffer as DataBufferByte).data
        val lut = IntArray(256) { v ->
            var c = v / 255f + f.brightness
            val k = (1 + f.contrast) / (1.0001f - f.contrast)
            c = (c - 0.5f) * k + 0.5f
            (c.coerceIn(0f, 1f) * 255).roundToInt()
        }
        val sat = 1 + f.saturation / 100f
        var i = 0
        while (i < data.size - 2) {
            var b = lut[data[i].toInt() and 0xFF].toFloat()
            var g = lut[data[i + 1].toInt() and 0xFF].toFloat()
            var r = lut[data[i + 2].toInt() and 0xFF].toFloat()
            if (sat != 1f) {
                val gray = 0.299f * r + 0.587f * g + 0.114f * b
                r = gray + (r - gray) * sat; g = gray + (g - gray) * sat; b = gray + (b - gray) * sat
            }
            data[i] = (b * fade).roundToInt().coerceIn(0, 255).toByte()
            data[i + 1] = (g * fade).roundToInt().coerceIn(0, 255).toByte()
            data[i + 2] = (r * fade).roundToInt().coerceIn(0, 255).toByte()
            i += 3
        }
    }

    /** Same maths as the Android GPU effect: edge-aware denoise, unsharp mask, low-light gamma. 3-byte BGR images. */
    fun enhance(img: BufferedImage, f: ColorFilters) {
        val buf = img.raster.dataBuffer as? DataBufferByte ?: return
        val d = buf.data
        val w = img.width; val h = img.height
        if (d.size < w * h * 3) return
        val src = d.copyOf()
        val gamma = 1.0 - 0.45 * f.lowLight
        val lut = IntArray(256) { v -> (Math.pow(v / 255.0, gamma) * 255).roundToInt().coerceIn(0, 255) }
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val o = (y * w + x) * 3
            for (ch in 0..2) {
                var s = 0
                for (dy in -1..1) { val r = ((y + dy) * w + x - 1) * 3 + ch; s += (src[r].toInt() and 0xFF) + (src[r + 3].toInt() and 0xFF) + (src[r + 6].toInt() and 0xFF) }
                val c = (src[o + ch].toInt() and 0xFF).toFloat(); val blur = s / 9f
                val diff = kotlin.math.abs(c - blur) / 255f
                val edge = ((diff - 0.03f) / 0.12f).coerceIn(0f, 1f)
                var v = c + (blur - c) * f.denoise * (1f - edge * edge * (3 - 2 * edge))
                v += f.sharpen * 1.4f * (v - blur)
                d[o + ch] = lut[v.roundToInt().coerceIn(0, 255)].toByte()
            }
        }
    }
}
