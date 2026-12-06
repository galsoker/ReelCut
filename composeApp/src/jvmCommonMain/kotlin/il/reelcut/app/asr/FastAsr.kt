package il.reelcut.app.asr

import il.reelcut.app.model.CaptionWord
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A speech model that turns one ≤30 s window of log-mel features into token ids (ONNX Runtime on each platform). */
interface FastAsrEngine {
    val tokenizer: ByteLevelTokenizer
    fun decode(mel: FloatArray, maxTokens: Int): List<Int>
    fun close()
}

/**
 * Fast on-device Hebrew transcription:
 * 1. finds speech with an energy VAD and cuts it at pauses into chunks of ≤ 12 s,
 * 2. transcribes each chunk (one encoder pass, greedy decoding),
 * 3. places every word on the chunk's voiced frames by length, so captions follow the speech closely.
 */
class FastTranscriber(private val engine: FastAsrEngine) {
    companion object {
        private const val SR = MelFeatures.SR
        private const val FRAME = SR / 50 // 20 ms
        private const val MAX_CHUNK_S = 12.0
    }

    private val mel = MelFeatures()

    data class Chunk(val startFrame: Int, val endFrame: Int)

    suspend fun transcribe(pcm: FloatArray, onProgress: (Float) -> Unit): List<CaptionWord> {
        val frames = pcm.size / FRAME
        if (frames < 5) return emptyList()
        val db = DoubleArray(frames) { f ->
            var s = 0.0; val o = f * FRAME
            for (i in o until o + FRAME) s += pcm[i] * pcm[i]
            val r = sqrt(s / FRAME); if (r < 1e-7) -140.0 else 20 * log10(r)
        }
        val sorted = db.sortedArray()
        val floor = sorted[(frames * 0.1).toInt()]
        val loud = sorted[(frames * 0.95).toInt().coerceAtMost(frames - 1)]
        val thr = max(floor + 9.0, min(-48.0, loud - 35.0))
        val voiced = BooleanArray(frames) { db[it] > thr }
        fill(voiced, true, 5, false)   // drop clicks < 100 ms
        fill(voiced, false, 12, true)  // bridge gaps < 240 ms inside phrases

        // speech runs → chunks (cut at pauses, ≤ 12 s)
        val runs = ArrayList<IntArray>()
        var f = 0
        while (f < frames) { if (!voiced[f]) { f++; continue }; val s = f; while (f < frames && voiced[f]) f++; runs.add(intArrayOf(s, f)) }
        val maxFrames = (MAX_CHUNK_S * 50).toInt()
        val chunks = ArrayList<Chunk>()
        for (r in runs) {
            val last = chunks.lastOrNull()
            if (last != null && r[1] - last.startFrame <= maxFrames && r[0] - last.endFrame < 50) chunks[chunks.size - 1] = Chunk(last.startFrame, r[1])
            else if (r[1] - r[0] > maxFrames) { var s = r[0]; while (s < r[1]) { chunks.add(Chunk(s, min(r[1], s + maxFrames))); s += maxFrames } }
            else chunks.add(Chunk(r[0], r[1]))
        }

        val words = ArrayList<CaptionWord>()
        chunks.forEachIndexed { ci, c ->
            coroutineContext.ensureActive()
            val a = max(0, c.startFrame - 8) * FRAME          // 160 ms of context on each side
            val b = min(frames, c.endFrame + 8) * FRAME
            val ids = engine.decode(mel.compute(pcm.copyOfRange(a, b)), maxTokens = (((b - a) / SR.toDouble()) * 14 + 16).toInt().coerceAtMost(224))
            val text = engine.tokenizer.decode(ids).replace(Regex("\\s+"), " ").trim()
            if (text.isNotEmpty()) words.addAll(placeWords(text, voiced, c))
            onProgress((ci + 1f) / chunks.size)
        }
        return words
    }

    /** Spreads the words over the chunk's voiced frames, proportionally to their length. */
    private fun placeWords(text: String, voiced: BooleanArray, c: Chunk): List<CaptionWord> {
        val parts = text.split(' ').filter { it.isNotBlank() }
        if (parts.isEmpty()) return emptyList()
        val vf = (c.startFrame until c.endFrame).filter { voiced[it] }.ifEmpty { (c.startFrame until c.endFrame).toList() }
        val weights = parts.map { it.length + 1.0 }
        val total = weights.sum()
        var acc = 0.0
        return parts.mapIndexed { i, w ->
            val s = vf[((acc / total) * vf.size).toInt().coerceIn(0, vf.size - 1)]
            acc += weights[i]
            val e = vf[((acc / total) * vf.size).toInt().coerceIn(0, vf.size - 1)].coerceAtLeast(s + 3)
            CaptionWord(w, s * 20L, e * 20L + if (i == parts.size - 1) 20L else 0L)
        }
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
