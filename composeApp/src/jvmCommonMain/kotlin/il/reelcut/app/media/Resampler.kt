package il.reelcut.app.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Band-limited windowed-sinc resampler with a precomputed polyphase table
 * (fast enough for minutes of audio on a phone). Good quality for speech recognition and voiceover.
 */
object Resampler {
    private const val PHASES = 256

    fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (input.isEmpty() || fromRate == toRate) return input
        val ratio = toRate.toDouble() / fromRate
        val outLen = (input.size * ratio).toInt()
        val out = FloatArray(outLen)
        val cutoff = min(1.0, ratio) * 0.95          // low-pass below the new Nyquist frequency
        val support = 16.0 / cutoff
        val k = ceil(support).toInt()
        val taps = 2 * k
        // table[p][t] = kernel value for fractional phase p/PHASES and tap t (offset t - k + 1).
        val table = Array(PHASES + 1) { p ->
            val frac = p.toDouble() / PHASES
            val row = FloatArray(taps)
            var norm = 0.0
            for (t in 0 until taps) {
                val d = (t - k + 1) - frac
                if (abs(d) > support) continue
                val x = d * cutoff
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                val w = 0.5 + 0.5 * cos(PI * d / support)
                row[t] = (sinc * w).toFloat()
                norm += row[t]
            }
            if (norm != 0.0) for (t in 0 until taps) row[t] = (row[t] / norm).toFloat()
            row
        }
        val last = input.size - 1
        for (i in 0 until outLen) {
            val center = i / ratio
            val base = floor(center).toInt()
            val row = table[((center - base) * PHASES).toInt().coerceIn(0, PHASES)]
            var acc = 0f
            var j = base - k + 1
            for (t in 0 until taps) {
                if (j in 0..last) acc += input[j] * row[t]
                j++
            }
            out[i] = acc
        }
        return out
    }
}
