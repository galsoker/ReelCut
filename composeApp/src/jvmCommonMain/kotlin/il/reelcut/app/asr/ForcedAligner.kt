package il.reelcut.app.asr

import il.reelcut.app.model.CaptionWord
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Forced alignment: given the final words (from any recognizer, Gemini or a manual fix) and rough times,
 * finds where each word is actually spoken in the audio.
 *
 * Method (tested on Hebrew in CI): the words are tokenized with Ozen's Hebrew BPE and fed to Ozen's decoder
 * together with the audio; the cross-attention of its upper layers says which 20 ms frames each token listens to,
 * and dynamic time warping turns that into a monotonic token → frame path (Whisper's timing method).
 * The result is then snapped to the speech found by an energy VAD: a word starts on speech and never spans a pause.
 * Chunks whose result looks wrong are retried in two smaller halves.
 */
class ForcedAligner(private val engine: FastAsrEngine) {
    companion object {
        const val SR = MelFeatures.SR
        const val FRAME = SR / 50          // 20 ms
        private const val MAX_CHUNK_MS = 12_000L
        private const val CONTEXT_MS = 160L
    }

    private val mel = MelFeatures()

    /** Speech mask (20 ms frames) of a whole recording, same VAD as the fast transcriber. */
    class Speech(val voiced: BooleanArray) {
        fun fraction(startMs: Long, endMs: Long): Float {
            val a = (startMs / 20).toInt().coerceIn(0, voiced.size); val b = (endMs / 20).toInt().coerceIn(a, voiced.size)
            if (b <= a) return 0f
            var n = 0; for (i in a until b) if (voiced[i]) n++
            return n.toFloat() / (b - a)
        }
    }

    fun speech(pcm: FloatArray): Speech {
        val frames = pcm.size / FRAME
        if (frames == 0) return Speech(BooleanArray(0))
        val db = DoubleArray(frames) { f ->
            var s = 0.0; val o = f * FRAME
            for (i in o until o + FRAME) s += pcm[i] * pcm[i]
            val r = sqrt(s / FRAME); if (r < 1e-7) -140.0 else 20 * log10(r)
        }
        val sorted = db.sortedArray()
        val floor = sorted[(frames * 0.1).toInt()]
        val loud = sorted[(frames * 0.95).toInt().coerceAtMost(frames - 1)]
        val thr = max(floor + 9.0, min(-48.0, loud - 35.0))
        val v = BooleanArray(frames) { db[it] > thr }
        fill(v, true, 5, false); fill(v, false, 12, true)
        return Speech(v)
    }

    /**
     * @param words final words with rough times (ms, same clock as [pcm])
     * @return the same words with aligned times and an alignment confidence in [CaptionWord.conf]
     */
    suspend fun align(pcm: FloatArray, words: List<CaptionWord>, sp: Speech = speech(pcm), onProgress: (Float) -> Unit = {}): List<CaptionWord> {
        if (words.isEmpty()) return words
        val totalMs = pcm.size * 1000L / SR
        val chunks = chunk(words)
        val out = ArrayList<CaptionWord>(words.size)
        chunks.forEachIndexed { ci, idx ->
            coroutineContext.ensureActive()
            out.addAll(alignChunk(pcm, words.subList(idx.first, idx.last + 1), sp, totalMs, depth = 0))
            onProgress((ci + 1f) / chunks.size)
        }
        return out
    }

    /** Groups words (by their rough times) into windows of at most 12 s. */
    private fun chunk(words: List<CaptionWord>): List<IntRange> {
        val res = ArrayList<IntRange>()
        var from = 0
        for (i in 1..words.size) {
            val endHere = i == words.size || words[i].endMs - words[from].startMs > MAX_CHUNK_MS
            if (endHere) { res.add(from until i); from = i }
        }
        return res
    }

    private fun alignChunk(pcm: FloatArray, ws: List<CaptionWord>, sp: Speech, totalMs: Long, depth: Int): List<CaptionWord> {
        val startMs = (ws.first().startMs - 400).coerceAtLeast(0)
        val endMs = (ws.last().endMs + 400).coerceAtMost(totalMs).coerceAtMost(startMs + 29_000)
        val a = (startMs * SR / 1000).toInt().coerceIn(0, pcm.size)
        val b = (endMs * SR / 1000).toInt().coerceIn(a, pcm.size)
        if (b - a < FRAME * 5) return ws.map { it.copy(conf = it.conf * 0.5f, flag = it.flag ?: "בלי שמע") }
        val tokensPerWord = engine.tokenizer.encodeWords(ws.map { it.text })
        val tokens = tokensPerWord.flatten()
        val starts = runCatching { engine.forceAlign(mel.compute(pcm.copyOfRange(a, b)), tokens, (b - a) / FRAME) }.getOrNull()
        if (starts == null || starts.size != tokens.size + 1) return ws.map { it.copy(conf = it.conf * 0.6f) }
        val offset = (startMs / 20).toInt()
        var k = 0
        val timed = ws.mapIndexed { i, w ->
            val n = tokensPerWord[i].size
            if (n == 0) return@mapIndexed w.copy(conf = w.conf * 0.5f, flag = w.flag ?: "לא זוהה בטוקנים")
            var s = offset + starts[k]
            var e = offset + starts[k + n]
            k += n
            // start on speech; stop at the first silence ≥ 300 ms inside the word
            val v = sp.voiced
            val hi = min(e, v.size)
            var j = s
            while (j < hi && !v[j]) j++
            if (j < hi && j - s >= 5) s = j
            var run = 0; j = s
            while (j < hi) { if (v[j]) run = 0 else if (++run >= 15) { e = j - run + 1; break }; j++ }
            if (e < s + 3) e = s + 3
            w.copy(startMs = s * 20L, endMs = e * 20L)
        }
        // A collapsed path (many words on the same frame) or most words in silence → retry in halves.
        val collapsed = timed.size >= 4 && timed.map { it.startMs }.distinct().size < timed.size * 0.6
        val silent = timed.count { sp.fraction(it.startMs, it.endMs) < 0.2f } > timed.size / 3
        if ((collapsed || silent) && depth < 2 && ws.size >= 4) {
            val mid = splitPoint(ws)
            return alignChunk(pcm, ws.subList(0, mid), sp, totalMs, depth + 1) + alignChunk(pcm, ws.subList(mid, ws.size), sp, totalMs, depth + 1)
        }
        return timed.map { w ->
            val voicedFrac = sp.fraction(w.startMs, w.endMs)
            val c = (w.conf * (0.5f + 0.5f * voicedFrac) * (if (collapsed) 0.6f else 1f)).coerceIn(0f, 1f)
            w.copy(conf = c)
        }
    }

    /** Split at the largest gap between rough word times. */
    private fun splitPoint(ws: List<CaptionWord>): Int {
        var best = ws.size / 2; var gap = -1L
        for (i in 1 until ws.size) { val g = ws[i].startMs - ws[i - 1].endMs; if (g > gap && i in 2..ws.size - 2) { gap = g; best = i } }
        return best
    }

    private fun fill(a: BooleanArray, value: Boolean, maxLen: Int, replace: Boolean) {
        var i = 0
        while (i < a.size) {
            if (a[i] != value) { i++; continue }
            val s = i; while (i < a.size && a[i] == value) i++
            if (i - s <= maxLen && s > 0 && i < a.size) for (k in s until i) a[k] = replace
        }
    }
}
