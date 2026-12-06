package il.reelcut.app.audio

import kotlin.math.sqrt

/** Finds where speech is present in a voiceover, so the original audio is lowered only there. */
object VoiceActivity {
    /** Returns ranges in milliseconds relative to the start of [samples]. */
    fun detect(samples: FloatArray, sampleRate: Int, thresholdDb: Double = -38.0, holdMs: Long = 350): List<LongRange> {
        val win = sampleRate / 50 // 20 ms
        if (samples.size < win) return emptyList()
        val thr = Math.pow(10.0, thresholdDb / 20)
        val ranges = ArrayList<LongRange>()
        var start = -1L
        var lastActive = -1L
        var i = 0
        while (i + win <= samples.size) {
            var s = 0.0
            for (k in i until i + win) s += samples[k] * samples[k]
            val rms = sqrt(s / win)
            val t = i * 1000L / sampleRate
            if (rms > thr) {
                if (start < 0) start = t
                lastActive = t + 20
            } else if (start >= 0 && t - lastActive > holdMs) {
                ranges.add(start..lastActive); start = -1
            }
            i += win
        }
        if (start >= 0) ranges.add(start..lastActive)
        return ranges
    }
}
