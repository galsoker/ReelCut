package il.reelcut.app.asr

import il.reelcut.app.model.CaptionWord
import il.reelcut.app.whisper.SpeechLanguage
import il.reelcut.app.whisper.Transcriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * "AI transcription": several engines, then forced alignment and quality control.
 *  1. Ozen (fast, on device) and Whisper large-v3-turbo by ivrit.ai (on device, if downloaded) transcribe independently.
 *  2. Their words are aligned to each other; Turbo's text leads (lower error rate), disagreements are flagged.
 *  3. Optional: Gemini listens to each ≤ 50 s segment with both transcripts and returns the spoken words (no times).
 *  4. The final words are force-aligned to the audio (see [ForcedAligner]).
 *  5. Quality control flags words that are too short/long, in silence, or disputed.
 * Engine results are cached per audio file, so a re-run only redoes what changed.
 */
class AccuratePipeline(
    private val engine: FastAsrEngine,
    private val cacheDir: File?,
) {
    data class Options(val turboModel: File?, val geminiKey: String?, val geminiModel: String = GeminiVerifier.DEFAULT_MODEL, val language: SpeechLanguage = SpeechLanguage.HEBREW)
    data class Report(val words: List<CaptionWord>, val engines: List<String>, val geminiSegments: Int, val geminiFailed: Int, val flagged: Int, val audioSeconds: Double, val geminiError: String? = null)
    private var lastGeminiError: String? = null

    @Serializable private data class W(val t: String, val s: Long, val e: Long)
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun cached(key: String, compute: suspend () -> List<CaptionWord>): List<CaptionWord> {
        val f = cacheDir?.let { File(it, "asr_$key.json") }
        if (f != null && f.exists()) runCatching { return json.decodeFromString(ListSerializer(W.serializer()), f.readText()).map { CaptionWord(it.t, it.s, it.e) } }
        val r = compute()
        if (f != null) runCatching { f.parentFile?.mkdirs(); f.writeText(json.encodeToString(ListSerializer(W.serializer()), r.map { W(it.text, it.startMs, it.endMs) })) }
        return r
    }

    /** @param pcm mono 16 kHz audio (normalised), @param audioKey identifies the audio for the cache */
    suspend fun run(pcm: FloatArray, audioKey: String, opt: Options, onProgress: (String, Float) -> Unit): Report = withContext(Dispatchers.Default) {
        val engines = ArrayList<String>()
        val hasTurbo = opt.turboModel?.exists() == true
        val wOzen = 0.15f; val wTurbo = if (hasTurbo) 0.55f else 0f; val wGem = if (opt.geminiKey.isNullOrBlank()) 0f else 0.15f
        val wAlign = 1f - wOzen - wTurbo - wGem

        onProgress("מנוע 1 (Ozen)…", 0f)
        val ozen = cached("ozen_$audioKey") {
            FastTranscriber(engine).transcribe(pcm) { p -> onProgress("מנוע 1 (Ozen)… ${(p * 100).toInt()}%", wOzen * p) }
        }
        engines += "Ozen-v1"
        coroutineContext.ensureActive()

        var words = ozen
        if (hasTurbo) {
            val turbo = cached("turbo_$audioKey") {
                Transcriber.transcribeWords(pcm, opt.turboModel!!, opt.language) { _, p -> onProgress("מנוע 2 (ivrit.ai Turbo)… ${(p * 100).toInt()}%", wOzen + wTurbo * p) }
            }
            engines += "ivrit.ai Whisper large-v3-turbo"
            words = WordMerge.combine(primary = turbo, secondary = ozen)
        }
        coroutineContext.ensureActive()

        var gemSeg = 0; var gemFail = 0
        if (!opt.geminiKey.isNullOrBlank() && words.isNotEmpty()) {
            val gem = GeminiVerifier(opt.geminiKey, opt.geminiModel)
            val segments = segments(words, 50_000)
            val out = ArrayList<CaptionWord>()
            var stop = false
            segments.forEachIndexed { i, seg ->
                coroutineContext.ensureActive()
                onProgress("בדיקה עם Gemini ${i + 1}/${segments.size}…", wOzen + wTurbo + wGem * i / segments.size)
                val segWords = words.subList(seg.first, seg.last + 1)
                val a = ((segWords.first().startMs - 300).coerceAtLeast(0) * 16).toInt().coerceIn(0, pcm.size)
                val b = ((segWords.last().endMs + 300) * 16).toInt().coerceIn(a, pcm.size)
                val ozenText = ozen.filter { it.endMs > segWords.first().startMs - 300 && it.startMs < segWords.last().endMs + 300 }.joinToString(" ") { it.text }
                val primaryText = segWords.joinToString(" ") { it.text }
                if (stop) { out.addAll(segWords); return@forEachIndexed }
                try {
                    val r = gem.verifyWithRetry(pcm.copyOfRange(a, b), primaryText, ozenText, opt.language.code)
                    out.addAll(WordMerge.retext(segWords, r.words, r.uncertain)); gemSeg++
                } catch (e: GeminiVerifier.GeminiException) {
                    gemFail++; out.addAll(segWords)
                    if (!e.retryable) { stop = true; lastGeminiError = e.message }
                }
            }
            words = out
            if (gemSeg > 0) engines += "Gemini (${opt.geminiModel})"
        }
        coroutineContext.ensureActive()

        onProgress("סנכרון מילה-מילה לאודיו…", 1f - wAlign)
        val aligner = ForcedAligner(engine)
        val sp = aligner.speech(pcm)
        val aligned = aligner.align(pcm, words, sp) { p -> onProgress("סנכרון מילה-מילה לאודיו… ${(p * 100).toInt()}%", 1f - wAlign + wAlign * p) }
        val checked = qualityControl(aligned, sp)
        Report(checked, engines, gemSeg, gemFail, checked.count { it.flag != null }, pcm.size / 16000.0, lastGeminiError)
    }

    /** Word index ranges of at most [maxMs] each, cut at the largest pause available. */
    private fun segments(words: List<CaptionWord>, maxMs: Long): List<IntRange> {
        val res = ArrayList<IntRange>(); var from = 0
        while (from < words.size) {
            var to = from
            while (to + 1 < words.size && words[to + 1].endMs - words[from].startMs <= maxMs) to++
            if (to + 1 < words.size && to > from + 4) {
                val cut = (from + 2..to).maxByOrNull { words[it].startMs - words[it - 1].endMs } ?: to
                if (words[cut].startMs - words[cut - 1].endMs > 150) to = cut - 1
            }
            res.add(from..to); from = to + 1
        }
        return res
    }

    companion object {
        /** Flags words a person should look at; keeps earlier flags (engine disagreement, Gemini uncertainty). */
        fun qualityControl(words: List<CaptionWord>, sp: ForcedAligner.Speech): List<CaptionWord> = words.mapIndexed { i, w ->
            val dur = w.endMs - w.startMs
            val letters = w.text.count { it.isLetterOrDigit() }.coerceAtLeast(1)
            val prev = words.getOrNull(i - 1)
            val reason = when {
                w.flag != null -> w.flag
                dur < 60 -> "קצרה מדי"
                dur > maxOf(1500L, 220L * letters) -> "ארוכה מדי"
                sp.fraction(w.startMs, w.endMs) < 0.25f -> "נראית בתוך שקט"
                prev != null && w.startMs < prev.endMs - 40 -> "חופפת למילה הקודמת"
                else -> null
            }
            if (reason == w.flag) w else w.copy(flag = reason, conf = w.conf * 0.7f)
        }
    }
}
