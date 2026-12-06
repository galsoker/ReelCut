package il.reelcut.app.audio

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Offline background-noise reduction (spectral gating), 100% on-device and free.
 *
 * 1. Finds the quietest 15% of the recording and learns the noise spectrum from it
 *    (air conditioner hum, fan, hiss, room tone).
 * 2. Removes that spectrum from every frame with a smoothed Wiener-style gain,
 *    keeping a small floor so the voice never sounds "underwater".
 *
 * Stationary noise (AC, fans, hiss, traffic rumble) is removed very well. Gusty wind is reduced but
 * not removed completely, so the live recorder also turns on Android's built-in noise suppressor.
 */
object Denoiser {
    private const val N = 1024
    private const val HOP = N / 4

    suspend fun process(input: FloatArray, strength: Float = 1f, onProgress: (Float) -> Unit = {}): FloatArray {
        if (input.size < N * 4) return input
        val fft = FFT(N)
        val window = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / N) }
        val frames = (input.size - N) / HOP + 1
        val bins = N / 2 + 1
        val re = DoubleArray(N)
        val im = DoubleArray(N)

        // Pass 1: frame energies -> pick the quietest frames.
        val energy = DoubleArray(frames)
        for (f in 0 until frames) {
            var e = 0.0
            val off = f * HOP
            for (i in 0 until N) { val s = input[off + i] * window[i]; e += s * s }
            energy[f] = e
        }
        val threshold = energy.sortedArray()[(frames * 0.15).toInt().coerceIn(0, frames - 1)]

        // Pass 2: average power spectrum of quiet frames = noise profile.
        val noise = DoubleArray(bins)
        var count = 0
        for (f in 0 until frames) {
            if (energy[f] > threshold) continue
            spectrum(input, f * HOP, window, re, im, fft)
            for (b in 0 until bins) noise[b] += re[b] * re[b] + im[b] * im[b]
            count++
        }
        if (count == 0) return input
        for (b in 0 until bins) noise[b] /= count
        coroutineContext.ensureActive()

        // Pass 3: gain per bin, smoothed over time, overlap-add resynthesis.
        val out = FloatArray(input.size)
        val prevGain = DoubleArray(bins) { 1.0 }
        val power = DoubleArray(bins)
        val smoothPower = DoubleArray(bins)
        val over = 2.0 * strength           // over-subtraction factor
        val floor = 0.012                    // power floor: noise-only bins drop ≈ 19 dB, never to dead silence
        for (f in 0 until frames) {
            if (f % 256 == 0) { coroutineContext.ensureActive(); onProgress(f.toFloat() / frames) }
            val off = f * HOP
            spectrum(input, off, window, re, im, fft)
            // Power smoothed over time and neighbouring bins: random noise peaks no longer slip through
            // as "musical noise", while real speech (strong and lasting) still passes.
            for (b in 0 until bins) power[b] = re[b] * re[b] + im[b] * im[b]
            for (b in 0 until bins) {
                val nb = (power[maxOf(0, b - 1)] + 2 * power[b] + power[minOf(bins - 1, b + 1)]) / 4
                smoothPower[b] = if (f == 0) nb else 0.5 * smoothPower[b] + 0.5 * nb
            }
            for (b in 0 until bins) {
                val p = smoothPower[b]
                var g = if (p <= 1e-20) floor else max(floor, (p - over * noise[b]) / p)
                g = sqrt(g)
                // Fast attack (voice starts), slower release (avoid musical noise).
                g = if (g > prevGain[b]) 0.6 * g + 0.4 * prevGain[b] else 0.3 * g + 0.7 * prevGain[b]
                prevGain[b] = g
                re[b] *= g; im[b] *= g
                if (b in 1 until N / 2) { re[N - b] = re[b]; im[N - b] = -im[b] }
            }
            fft.transform(re, im, inverse = true)
            for (i in 0 until N) out[off + i] += (re[i] * window[i]).toFloat()
        }
        onProgress(1f)
        // Divide by the summed squared window of the frames that covered each sample (≤ 4 frames).
        for (i in out.indices) {
            val fLast = minOf(frames - 1, i / HOP)
            val fFirst = maxOf(0, (i - N + HOP) / HOP)
            var norm = 0.0
            for (f in fFirst..fLast) { val k = i - f * HOP; if (k in 0 until N) norm += window[k] * window[k] }
            out[i] = if (norm > 1e-3) (out[i] / norm).toFloat() else input[i]
        }
        return out
    }

    private fun spectrum(x: FloatArray, off: Int, w: DoubleArray, re: DoubleArray, im: DoubleArray, fft: FFT) {
        for (i in 0 until N) { re[i] = x[off + i] * w[i]; im[i] = 0.0 }
        fft.transform(re, im, inverse = false)
    }
}
