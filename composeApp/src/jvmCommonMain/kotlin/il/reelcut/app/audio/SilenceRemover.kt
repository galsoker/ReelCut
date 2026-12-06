package il.reelcut.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dead-air removal for voiceovers: finds speech, removes long silences (and optionally breaths / empty
 * room noise), keeps a short natural breathing gap, and joins the speech parts with an equal-power
 * crossfade so there are no clicks. Pure Kotlin, offline.
 */
object SilenceRemover {

    data class Settings(
        /** Silences longer than this are shortened (0.3–0.5 s is typical for short-form). */
        val minSilenceMs: Int = 400,
        /** Natural gap kept on each side of speech (0.10–0.15 s sounds natural). */
        val keepPaddingMs: Int = 120,
        /** How far above the noise floor speech must be. Lower = keeps more quiet speech. */
        val sensitivityDb: Float = 10f,
        /** Also cut heavy breaths (noisy, unvoiced, mid-level sounds between phrases). */
        val removeBreaths: Boolean = true,
        val crossfadeMs: Int = 12,
    )

    data class Result(
        val samples: FloatArray,
        /** Kept ranges in the input, in ms. */
        val keptRanges: List<LongRange>,
        val removedMs: Long,
        val inputMs: Long,
        val outputMs: Long,
    )

    private const val FRAME_MS = 10

    fun process(input: FloatArray, sampleRate: Int, s: Settings = Settings()): Result {
        val frame = sampleRate * FRAME_MS / 1000
        val n = input.size / frame
        val inputMs = input.size * 1000L / sampleRate
        if (n < 10) return Result(input, listOf(0L..inputMs), 0, inputMs, inputMs)

        // 1) Frame features: level (dB), spectral flatness proxy (zero-crossing rate) and voicing.
        val db = DoubleArray(n)
        val zcr = DoubleArray(n)
        for (f in 0 until n) {
            val off = f * frame
            var sum = 0.0
            var zc = 0
            for (i in 0 until frame) {
                val v = input[off + i]
                sum += v * v
                if (i > 0 && (v >= 0f) != (input[off + i - 1] >= 0f)) zc++
            }
            val rms = sqrt(sum / frame)
            db[f] = if (rms < 1e-7) -140.0 else 20 * log10(rms)
            zcr[f] = zc.toDouble() / frame
        }
        val sorted = db.sortedArray()
        val noiseFloor = sorted[(n * 0.1).toInt()]
        val speechLevel = sorted[(n * 0.9).toInt().coerceAtMost(n - 1)]
        val threshold = max(noiseFloor + s.sensitivityDb, min(-50.0, speechLevel - 30.0))

        val speech = BooleanArray(n) { db[it] > threshold }

        // 2) Breaths: clearly above the floor but well below speech, noisy (high ZCR) and unvoiced.
        if (s.removeBreaths) {
            for (f in 0 until n) {
                if (!speech[f]) continue
                val belowSpeech = db[f] < speechLevel - 12
                val noisy = zcr[f] > 0.18
                if (belowSpeech && noisy && !isVoiced(input, f * frame, frame * 3, sampleRate)) speech[f] = false
            }
        }

        // 3) Remove tiny islands (clicks, < 60 ms) and fill short gaps (< 80 ms) inside words.
        fillRuns(speech, value = true, maxLen = 6, replaceWith = false)
        fillRuns(speech, value = false, maxLen = 8, replaceWith = true)

        // 4) Silences shorter than minSilence stay untouched (natural rhythm).
        val minSilFrames = s.minSilenceMs / FRAME_MS
        fillRuns(speech, value = false, maxLen = minSilFrames - 1, replaceWith = true, keepEdges = true)

        // 5) Speech regions + padding, merged.
        val pad = s.keepPaddingMs / FRAME_MS
        val regions = ArrayList<IntRange>()
        var f = 0
        while (f < n) {
            if (!speech[f]) { f++; continue }
            val start = f
            while (f < n && speech[f]) f++
            val a = max(0, start - pad)
            val b = min(n, f + pad)
            if (regions.isNotEmpty() && a <= regions.last().last) regions[regions.size - 1] = regions.last().first..b
            else regions.add(a..b)
        }
        if (regions.isEmpty()) return Result(FloatArray(0), emptyList(), inputMs, inputMs, 0)

        // 6) Join with equal-power crossfades.
        val xf = (sampleRate * s.crossfadeMs / 1000).coerceAtLeast(1)
        val out = FloatArray(input.size)
        var size = 0
        val kept = ArrayList<LongRange>()
        for ((ri, r) in regions.withIndex()) {
            val a = r.first * frame
            val b = min(input.size, r.last * frame)
            kept.add((a * 1000L / sampleRate)..(b * 1000L / sampleRate))
            if (ri == 0 || size < xf || b - a < 2 * xf) {
                for (i in a until b) out[size++] = input[i]
                continue
            }
            val base = size - xf
            for (i in 0 until xf) {
                val t = (i + 0.5) / xf
                val fadeOut = cos(t * PI / 2).toFloat()
                val fadeIn = sin(t * PI / 2).toFloat()
                out[base + i] = out[base + i] * fadeOut + input[a + i] * fadeIn
            }
            for (i in a + xf until b) out[size++] = input[i]
        }
        val samples = out.copyOf(size)
        val outMs = samples.size * 1000L / sampleRate
        return Result(samples, kept, (inputMs - outMs).coerceAtLeast(0), inputMs, outMs)
    }

    /** Runs of [value] no longer than [maxLen] become [replaceWith]. With keepEdges, leading/trailing runs stay. */
    private fun fillRuns(a: BooleanArray, value: Boolean, maxLen: Int, replaceWith: Boolean, keepEdges: Boolean = false) {
        if (maxLen <= 0) return
        var i = 0
        while (i < a.size) {
            if (a[i] != value) { i++; continue }
            val start = i
            while (i < a.size && a[i] == value) i++
            val atEdge = start == 0 || i == a.size
            if (i - start <= maxLen && !(keepEdges && atEdge)) for (k in start until i) a[k] = replaceWith
        }
    }

    /** Normalized autocorrelation peak in the human pitch range (70–400 Hz). Voiced speech > 0.4. */
    private fun isVoiced(x: FloatArray, off: Int, len: Int, sr: Int): Boolean {
        val end = min(x.size, off + len)
        val n = end - off
        if (n < sr / 70 * 2) return false
        var e0 = 0.0
        for (i in off until end) e0 += x[i] * x[i]
        if (e0 < 1e-9) return false
        var best = 0.0
        val minLag = sr / 400
        val maxLag = sr / 70
        var lag = minLag
        while (lag <= maxLag) {
            var c = 0.0
            var e1 = 0.0
            for (i in off until end - lag) { c += x[i] * x[i + lag]; e1 += x[i + lag] * x[i + lag] }
            val r = c / sqrt(e0 * e1 + 1e-12)
            if (r > best) best = r
            lag += 2
        }
        return best > 0.4
    }

    /** Human-readable warning about the voiceover vs. the video timeline, or null if it fits. */
    fun timelineWarning(offsetMs: Long, durationMs: Long, videoMs: Long): String? {
        val end = offsetMs + durationMs
        return when {
            end > videoMs + 200 -> "הקול ארוך מהסרטון ב-%.1f שנ' – הסוף ייחתך. אפשר להזיז את הקול להתחלה או לקצר שתיקות.".format((end - videoMs) / 1000.0)
            videoMs - end > 1500 -> "הקול נגמר %.1f שנ' לפני סוף הסרטון.".format((videoMs - end) / 1000.0)
            else -> null
        }
    }
}
