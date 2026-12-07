package il.reelcut.app.engine

import il.reelcut.app.model.Segment
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Frame-exact cut points and click-free audio at cuts.
 *
 * Why: segment boundaries come from speech timing in milliseconds, not from the video's frame grid.
 * A boundary between two frames makes the decoder show a partial-duration frame, drop one or repeat one,
 * and the audio of each clip ends a few ms off its video. Over many jump cuts this reads as small jumps
 * and A/V drift. Snapping every boundary to the frame grid removes that; very short slivers are dropped.
 */
object CutMath {
    /** Length of the smooth-cut dissolve (A's last frame fades out over B). */
    const val DISSOLVE_MS = 160L
    /** Audio fade on each side of a real cut: long enough to kill the click, too short to hear. */
    const val AUDIO_EDGE_MS = 6.0

    /** Frame rate to export at: VFR phone clips report e.g. 24.25 or 29.97; snap to the nearest standard rate. */
    fun outputFps(fps: Float): Float {
        val std = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)
        val best = std.minByOrNull { abs(it - fps) }!!
        return if (abs(best - fps) <= 1.0f) best else fps.coerceIn(1f, 120f)
    }

    /** Snap boundaries to the frame grid, drop slivers shorter than 2 frames, merge clips that became contiguous. */
    fun normalize(segments: List<Segment>, fps: Float): List<Segment> {
        val f = 1000.0 / fps.coerceIn(1f, 240f)
        fun snap(ms: Long) = ((ms / f).roundToLong() * f).roundToLong()
        val out = ArrayList<Segment>(segments.size)
        for (s in segments) {
            val a = snap(s.sourceStartMs)
            val b = snap(s.sourceEndMs)
            if (b - a < 2 * f) continue
            val last = out.lastOrNull()
            if (last != null && abs(a - last.sourceEndMs) < f / 2 && last.zoom == s.zoom) {
                out[out.size - 1] = last.copy(sourceEndMs = b)
                continue
            }
            out += s.copy(sourceStartMs = a, sourceEndMs = b)
        }
        return out.ifEmpty { segments }
    }

    /** A real cut: the source jumps between clip [index]-1 and clip [index]. */
    data class Cut(val index: Int, val outputMs: Long, val prevSourceEndMs: Long, val prevZoom: Float)

    fun cuts(segments: List<Segment>): List<Cut> {
        if (segments.size < 2) return emptyList()
        val mapper = TimeMapper(segments)
        return (1 until segments.size).mapNotNull { i ->
            val a = segments[i - 1]; val b = segments[i]
            if (abs(b.sourceStartMs - a.sourceEndMs) <= 1) null // contiguous (e.g. punch-in split): no jump
            else Cut(i, mapper.segmentOutputStarts[i], a.sourceEndMs, a.zoom)
        }
    }

    /** 0..1 audio multiplier: a short V around each real cut so clips never meet with a click. */
    fun edgeGain(cutOutputs: LongArray, outputMs: Double): Float {
        if (cutOutputs.isEmpty()) return 1f
        var lo = 0; var hi = cutOutputs.size - 1
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (cutOutputs[mid] < outputMs) lo = mid + 1 else hi = mid }
        var d = abs(cutOutputs[lo] - outputMs)
        if (lo > 0) d = minOf(d, abs(cutOutputs[lo - 1] - outputMs))
        return if (d >= AUDIO_EDGE_MS) 1f else (d / AUDIO_EDGE_MS).toFloat()
    }
}
