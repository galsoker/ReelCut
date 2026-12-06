package il.reelcut.app.engine

import il.reelcut.app.model.Segment

/** Converts between output time (edited result) and source time (original file). */
class TimeMapper(private val segments: List<Segment>) {

    /** Output time at which each segment starts. */
    val segmentOutputStarts: LongArray = LongArray(segments.size).also { arr ->
        var acc = 0L
        segments.forEachIndexed { i, s -> arr[i] = acc; acc += s.durationMs }
    }

    val outputDurationMs: Long = segments.sumOf { it.durationMs }

    /** Returns (segment index, position inside the segment) for an output time. */
    fun locate(outputMs: Long): Pair<Int, Long> {
        if (segments.isEmpty()) return 0 to 0L
        val t = outputMs.coerceIn(0, (outputDurationMs - 1).coerceAtLeast(0))
        for (i in segments.indices.reversed()) {
            if (t >= segmentOutputStarts[i]) return i to (t - segmentOutputStarts[i])
        }
        return 0 to t
    }

    fun outputToSource(outputMs: Long): Long {
        if (segments.isEmpty()) return outputMs
        val (i, pos) = locate(outputMs)
        return segments[i].sourceStartMs + pos
    }

    /** All output-time ranges where the given source range is visible (a range can appear in several segments). */
    fun sourceRangeToOutput(startMs: Long, endMs: Long): List<LongRange> {
        val out = ArrayList<LongRange>()
        segments.forEachIndexed { i, s ->
            val a = maxOf(startMs, s.sourceStartMs)
            val b = minOf(endMs, s.sourceEndMs)
            if (b > a) {
                val base = segmentOutputStarts[i] - s.sourceStartMs
                out.add((a + base)..(b + base))
            }
        }
        return out
    }
}
