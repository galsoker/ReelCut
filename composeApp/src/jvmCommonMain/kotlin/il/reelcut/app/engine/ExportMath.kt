package il.reelcut.app.engine

import il.reelcut.app.model.Project

/** Small calculations shared by the preview and both exporters. */
object ExportMath {
    /** 0 = black, 1 = normal. 600 ms fades. */
    fun fadeFactor(project: Project, outMs: Long, total: Long = project.outputDurationMs): Float {
        var f = 1f
        if (project.motion.fadeIn) f = minOf(f, outMs / 600f)
        if (project.motion.fadeOut) f = minOf(f, (total - outMs) / 600f)
        return f.coerceIn(0f, 1f)
    }

    /** Gentle zoom-in: 1.0 → 1.08 over the whole video. */
    fun zoom(project: Project, outMs: Long, total: Long = project.outputDurationMs): Float {
        val slow = if (project.motion.slowZoom) 1f + 0.08f * (outMs.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f) else 1f
        return slow * segmentZoom(project, outMs)
    }

    /** Punch-in of the clip playing at [outMs] (Segment.zoom). */
    fun segmentZoom(project: Project, outMs: Long): Float {
        if (project.segments.none { it.zoom != 1f }) return 1f
        var t = 0L
        for (s in project.segments) { if (outMs < t + s.durationMs) return s.zoom; t += s.durationMs }
        return project.segments.last().zoom
    }

    fun anyZoom(project: Project) = project.motion.slowZoom || project.segments.any { it.zoom != 1f }

    /** Keeps aspect ratio, caps the short side (1080/720) or keeps the original; even numbers for the encoder. */
    fun outputSize(project: Project, maxShortSide: Int?): Pair<Int, Int> {
        val w = project.videoWidth; val h = project.videoHeight
        val short = minOf(w, h)
        val scale = if (maxShortSide != null && short > maxShortSide) maxShortSide.toFloat() / short else 1f
        fun even(v: Float) = (Math.round(v / 2f) * 2).coerceAtLeast(2)
        return even(w * scale) to even(h * scale)
    }

    fun bitrate(w: Int, h: Int, fps: Float): Int = (w.toLong() * h * fps * 0.15).toInt().coerceIn(4_000_000, 40_000_000)
}
