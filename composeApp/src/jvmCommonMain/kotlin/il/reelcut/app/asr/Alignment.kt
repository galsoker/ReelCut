package il.reelcut.app.asr

import kotlin.math.sqrt

/**
 * Word timing from the decoder's cross-attention (the method of OpenAI Whisper's timing.py):
 * per head, normalise each frame over the tokens, median-filter along time, average the heads,
 * then dynamic time warping finds the monotonic token → frame path.
 */
object Alignment {
    /**
     * @param attn cross attention [heads][rowsTotal][stride] (row 0 = start token)
     * @param frames encoder frames that hold real audio (20 ms each)
     * @return start frame for rows 1 until rowsTotal (text tokens, then end-of-text = end of the last token)
     */
    fun rowStarts(attn: FloatArray, heads: Int, rowsTotal: Int, stride: Int, frames: Int): IntArray {
        val rows = rowsTotal - 1
        val n = frames.coerceIn(1, stride)
        val m = Array(rows) { FloatArray(n) }
        val tmp = Array(rows) { FloatArray(n) }
        for (h in 0 until heads) {
            val base = h * rowsTotal * stride
            for (s in 0 until n) {
                var mean = 0.0
                for (r in 1..rows) mean += attn[base + r * stride + s]
                mean /= rows
                var v = 0.0
                for (r in 1..rows) { val d = attn[base + r * stride + s] - mean; v += d * d }
                val std = sqrt(v / (rows - 1).coerceAtLeast(1)).coerceAtLeast(1e-6)
                for (r in 1..rows) tmp[r - 1][s] = ((attn[base + r * stride + s] - mean) / std).toFloat()
            }
            for (r in 0 until rows) {
                val f = medianFilter(tmp[r], 7)
                for (s in 0 until n) m[r][s] += f[s] / heads
            }
        }
        return dtwStarts(m, rows, n)
    }

    /** Median filter with reflect padding (scipy/whisper behaviour). */
    fun medianFilter(x: FloatArray, width: Int): FloatArray {
        val half = width / 2
        if (x.size <= half) return x.copyOf()
        val win = FloatArray(width)
        return FloatArray(x.size) { i ->
            for (k in -half..half) {
                var j = i + k
                if (j < 0) j = -j
                if (j >= x.size) j = 2 * x.size - 2 - j
                win[k + half] = x[j.coerceIn(0, x.size - 1)]
            }
            win.sort(); win[half]
        }
    }

    /** DTW over cost = -m; returns, for each row, the first frame the path reaches it. */
    fun dtwStarts(m: Array<FloatArray>, rows: Int, n: Int): IntArray {
        val inf = Float.POSITIVE_INFINITY
        val cost = Array(rows + 1) { FloatArray(n + 1) { inf } }
        val trace = Array(rows + 1) { ByteArray(n + 1) }
        cost[0][0] = 0f
        for (j in 1..n) for (i in 1..rows) {
            val c0 = cost[i - 1][j - 1]; val c1 = cost[i - 1][j]; val c2 = cost[i][j - 1]
            val (c, t) = if (c0 < c1 && c0 < c2) c0 to 0 else if (c1 < c0 && c1 < c2) c1 to 1 else c2 to 2
            cost[i][j] = -m[i - 1][j - 1] + c
            trace[i][j] = t.toByte()
        }
        for (j in 0..n) trace[0][j] = 2
        for (i in 0..rows) trace[i][0] = 1
        val starts = IntArray(rows) { -1 }
        var i = rows; var j = n
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0) starts[i - 1] = j - 1   // walking backwards: the last write is the earliest frame
            when (trace[i][j].toInt()) { 0 -> { i--; j-- }; 1 -> i--; else -> j-- }
        }
        for (r in 0 until rows) if (starts[r] < 0) starts[r] = if (r > 0) starts[r - 1] else 0
        for (r in 1 until rows) if (starts[r] < starts[r - 1]) starts[r] = starts[r - 1]
        return starts
    }
}
