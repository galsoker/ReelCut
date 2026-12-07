package il.reelcut.app.audio

import il.reelcut.app.whisper.WhisperLib
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Voice clean-up, all on the device and free:
 *  - NOISE: RNNoise (xiph, a small neural network for speech): AC, fans, traffic, wind, keyboard, crowd.
 *  - ISOLATE: RNNoise fully + spectral gating of what is left between words: speech stands alone
 *    (background music is strongly reduced, not perfectly removed: that needs a much larger model).
 *  - DEREVERB: suppresses late room reflections (echo of empty rooms, bathrooms) by spectral decay estimation.
 * Falls back to the spectral gate ([Denoiser]) if the native library is missing.
 */
object AudioCleaner {
    enum class Mode(val label: String) { NOISE("ניקוי רעשים"), ISOLATE("בידוד קול"), DEREVERB("הסרת הד") }

    /** @param pcm48 mono 48 kHz */
    suspend fun clean(pcm48: FloatArray, modes: Set<Mode>, onProgress: (Float) -> Unit = {}): FloatArray {
        var x = pcm48
        if (Mode.DEREVERB in modes) { x = dereverb(x); onProgress(0.3f) }
        if (Mode.NOISE in modes || Mode.ISOLATE in modes) {
            x = runCatching { WhisperLib.rnnoise(x, 1f) }.getOrElse { Denoiser.process(x) }
            onProgress(0.7f)
        }
        if (Mode.ISOLATE in modes) x = Denoiser.process(x, strength = 1.6f)
        onProgress(1f)
        return x
    }

    /**
     * Late-reverb suppression (Lebart et al.): the reverberant power in a bin is the power ~50 ms earlier
     * decayed by exp(-2·3·ln10·Δt/T60); subtract it with a floor. T60 ≈ 0.5 s (typical room).
     */
    fun dereverb(x: FloatArray, t60: Double = 0.5): FloatArray {
        val n = 1024; val hop = n / 4
        if (x.size < n * 4) return x
        val fft = FFT(n)
        val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }
        val frames = (x.size - n) / hop + 1
        val bins = n / 2 + 1
        val delayFrames = max(1, (0.05 * 48000 / hop).toInt())
        val decay = Math.exp(-6.0 * Math.log(10.0) * (delayFrames * hop / 48000.0) / t60)
        val history = Array(delayFrames + 1) { DoubleArray(bins) }
        val out = DoubleArray(x.size); val norm = DoubleArray(x.size)
        val re = DoubleArray(n); val im = DoubleArray(n)
        for (f in 0 until frames) {
            val o = f * hop
            for (i in 0 until n) { re[i] = x[o + i] * win[i]; im[i] = 0.0 }
            fft.transform(re, im, false)
            val pow = DoubleArray(bins) { re[it] * re[it] + im[it] * im[it] }
            val old = history[f % (delayFrames + 1)]
            for (k in 0 until bins) {
                val late = decay * old[k]
                val g = max(0.15, 1.0 - late / (pow[k] + 1e-12)).let { sqrt(it) }
                re[k] *= g; im[k] *= g
                if (k in 1 until n / 2) { re[n - k] *= g; im[n - k] *= g }
            }
            history[f % (delayFrames + 1)] = pow
            fft.transform(re, im, true)
            for (i in 0 until n) { out[o + i] += re[i] * win[i]; norm[o + i] += win[i] * win[i] }
        }
        return FloatArray(x.size) { i -> if (norm[i] > 1e-6) (out[i] / norm[i]).toFloat() else x[i] }
    }
}
