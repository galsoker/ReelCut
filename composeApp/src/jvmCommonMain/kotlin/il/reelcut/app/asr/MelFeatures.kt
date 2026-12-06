package il.reelcut.app.asr

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * Whisper log-mel features, identical to Hugging Face's WhisperFeatureExtractor:
 * 16 kHz, 30 s window (480000 samples), n_fft 400, hop 160, periodic Hann, reflect padding,
 * 80 Slaney mel filters (0–8000 Hz), log10, clamp to (max - 8), (x + 4) / 4 → [80 × 3000].
 */
class MelFeatures(private val nMels: Int = 80) {
    companion object {
        const val SR = 16_000
        const val N_FFT = 400
        const val HOP = 160
        const val N_SAMPLES = 480_000
        const val N_FRAMES = 3000
        private const val BINS = N_FFT / 2 + 1
    }

    private val window = DoubleArray(N_FFT) { 0.5 - 0.5 * cos(2 * PI * it / N_FFT) }
    private val cosT = Array(BINS) { k -> DoubleArray(N_FFT) { n -> cos(2 * PI * k * n / N_FFT) } }
    private val sinT = Array(BINS) { k -> DoubleArray(N_FFT) { n -> sin(2 * PI * k * n / N_FFT) } }
    private val filters: Array<DoubleArray> = slaneyFilters()

    private fun hzToMel(f: Double): Double {
        val fSp = 200.0 / 3; val minLogHz = 1000.0; val minLogMel = minLogHz / fSp; val logStep = ln(6.4) / 27.0
        return if (f >= minLogHz) minLogMel + ln(f / minLogHz) / logStep else f / fSp
    }

    private fun melToHz(m: Double): Double {
        val fSp = 200.0 / 3; val minLogHz = 1000.0; val minLogMel = minLogHz / fSp; val logStep = ln(6.4) / 27.0
        return if (m >= minLogMel) minLogHz * kotlin.math.exp(logStep * (m - minLogMel)) else fSp * m
    }

    /** filters[m][k], Slaney scale + Slaney area normalization (librosa / transformers default for Whisper). */
    private fun slaneyFilters(): Array<DoubleArray> {
        val fftFreqs = DoubleArray(BINS) { it * (SR / 2.0) / (BINS - 1) }
        val mMin = hzToMel(0.0); val mMax = hzToMel(SR / 2.0)
        val pts = DoubleArray(nMels + 2) { melToHz(mMin + (mMax - mMin) * it / (nMels + 1)) }
        return Array(nMels) { m ->
            val lo = pts[m]; val ce = pts[m + 1]; val hi = pts[m + 2]
            val enorm = 2.0 / (hi - lo)
            DoubleArray(BINS) { k ->
                val f = fftFreqs[k]
                val down = (f - lo) / (ce - lo); val up = (hi - f) / (hi - ce)
                max(0.0, minOf(down, up)) * enorm
            }
        }
    }

    /** @param audio 16 kHz mono, at most 30 s (longer is cut). Returns row-major [nMels][3000]. */
    fun compute(audio: FloatArray): FloatArray {
        val x = DoubleArray(N_SAMPLES + N_FFT)
        val pad = N_FFT / 2
        val len = minOf(audio.size, N_SAMPLES)
        for (i in 0 until N_SAMPLES) x[pad + i] = if (i < len) audio[i].toDouble() else 0.0
        // reflect padding (numpy "reflect": edge sample not repeated)
        for (i in 1..pad) { x[pad - i] = x[pad + i]; x[pad + N_SAMPLES - 1 + i] = x[pad + N_SAMPLES - 1 - i] }

        val logMel = FloatArray(nMels * N_FRAMES)
        val power = DoubleArray(BINS)
        val frame = DoubleArray(N_FFT)
        var globalMax = -1e30
        for (t in 0 until N_FRAMES) {
            val off = t * HOP
            var any = false
            for (n in 0 until N_FFT) { val v = x[off + n] * window[n]; frame[n] = v; if (v != 0.0) any = true }
            if (any) {
                for (k in 0 until BINS) {
                    var re = 0.0; var im = 0.0
                    val c = cosT[k]; val s = sinT[k]
                    for (n in 0 until N_FFT) { val v = frame[n]; re += v * c[n]; im -= v * s[n] }
                    power[k] = re * re + im * im
                }
            } else java.util.Arrays.fill(power, 0.0)
            for (m in 0 until nMels) {
                val f = filters[m]
                var acc = 0.0
                for (k in 0 until BINS) acc += f[k] * power[k]
                val l = log10(max(acc, 1e-10))
                logMel[m * N_FRAMES + t] = l.toFloat()
                if (l > globalMax) globalMax = l
            }
        }
        val floor = (globalMax - 8.0).toFloat()
        for (i in logMel.indices) logMel[i] = (max(logMel[i], floor) + 4f) / 4f
        return logMel
    }
}
