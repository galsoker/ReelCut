package il.reelcut.app.whisper

import il.reelcut.app.platform.NoAudioTrackException
import il.reelcut.app.platform.Platform
import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.log10
import kotlin.math.sqrt

enum class SpeechLanguage(val code: String, val label: String) {
    HEBREW("he", "עברית"),
    ENGLISH("en", "English"),
    AUTO("auto", "זיהוי אוטומטי"),
}

/**
 * Offline speech-to-text with word timestamps. Keeps one model loaded in memory between runs.
 */
object Transcriber {
    private const val TAG = "Transcriber"
    const val SAMPLE_RATE = 16_000

    private val mutex = Mutex()
    private var ctxPtr = 0L
    private var loadedPath: String? = null

    /** Prompts in the target language teach the model to output punctuation and natural spelling. */
    private val prompts = mapOf(
        "he" to "שלום לכולם, ברוכים הבאים. היום אני אראה לכם משהו מגניב!",
        "en" to "Hello everyone, welcome back. Today I'll show you something cool!",
    )

    private var fastEngine: il.reelcut.app.asr.FastAsrEngine? = null

    /** The built-in fast engine (Ozen), loaded once and shared (also used for forced alignment). */
    @Synchronized
    fun obtainFastEngine(modelDir: File): il.reelcut.app.asr.FastAsrEngine {
        fastEngine?.takeIf { fastDir == modelDir.absolutePath }?.let { return it }
        fastEngine?.close()
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = if (Platform.services.isDesktop) (cores / 2).coerceIn(2, 8) else (cores / 2).coerceIn(2, 4)
        return Platform.services.createFastEngine(modelDir, threads).also { fastEngine = it; fastDir = modelDir.absolutePath }
    }
    private var fastDir: String? = null

    /** FAST path: Ozen-v1 on ONNX Runtime. A minute of video takes seconds. */
    suspend fun transcribeFast(media: File, modelDir: File, onProgress: (String, Float) -> Unit): List<CaptionLine> = withContext(Dispatchers.Default) {
        mutex.withLock {
            onProgress("מחלץ אודיו…", 0f)
            val pcm = try {
                Platform.services.media.decodeAudioMono(media, SAMPLE_RATE) { p -> onProgress("מחלץ אודיו…", p * 0.1f) }
            } catch (e: NoAudioTrackException) { throw TranscriptionException("לסרטון אין פס קול") }
            if (pcm.size < SAMPLE_RATE / 2) throw TranscriptionException("האודיו קצר מדי")
            normalize(pcm)
            if (fastEngine == null || fastDir != modelDir.absolutePath) {
                onProgress("טוען מודל…", 0.1f)
                fastEngine?.close()
                val cores = Runtime.getRuntime().availableProcessors()
                val threads = if (Platform.services.isDesktop) (cores / 2).coerceIn(2, 8) else (cores / 2).coerceIn(2, 4)
                fastEngine = Platform.services.createFastEngine(modelDir, threads)
                fastDir = modelDir.absolutePath
            }
            val words = il.reelcut.app.asr.FastTranscriber(fastEngine!!).transcribe(pcm) { p -> onProgress("מתמלל… ${(p * 100).toInt()}%", 0.15f + 0.84f * p) }
            groupIntoLines(words)
        }
    }

    fun abort() {
        val p = ctxPtr
        if (p != 0L) WhisperLib.requestAbort(p)
    }

    fun release() {
        if (ctxPtr != 0L) WhisperLib.freeContext(ctxPtr)
        ctxPtr = 0L; loadedPath = null
    }

    class TranscriptionException(message: String) : Exception(message)

    /**
     * @param onProgress stage text + 0..1
     * @return caption lines in SOURCE time (position in the original video)
     */
    suspend fun transcribe(
        media: File,
        model: File,
        language: SpeechLanguage,
        fastModel: Boolean,
        onProgress: (String, Float) -> Unit,
    ): List<CaptionLine> = withContext(Dispatchers.Default) {
        mutex.withLock {
            onProgress("מחלץ אודיו מהסרטון…", 0f)
            val pcm = try {
                Platform.services.media.decodeAudioMono(media, SAMPLE_RATE) { p -> onProgress("מחלץ אודיו מהסרטון…", p * 0.08f) }
            } catch (e: NoAudioTrackException) {
                throw TranscriptionException("לסרטון אין פס קול")
            }
            if (pcm.size < SAMPLE_RATE / 2) throw TranscriptionException("האודיו קצר מדי")
            normalize(pcm)

            val words = turboWordsLocked(pcm, model, language, fastModel, onProgress)
            onProgress("מסדר שורות כתוביות…", 0.99f)
            groupIntoLines(words)
        }
    }


    /** Whisper (whisper.cpp) words with DTW times for already-decoded, normalised 16 kHz audio. Thread-safe. */
    suspend fun transcribeWords(pcm: FloatArray, model: File, language: SpeechLanguage, onProgress: (String, Float) -> Unit): List<CaptionWord> =
        withContext(Dispatchers.Default) { mutex.withLock { turboWordsLocked(pcm, model, language, false, onProgress) } }

    private fun turboWordsLocked(pcm: FloatArray, model: File, language: SpeechLanguage, fastModel: Boolean, onProgress: (String, Float) -> Unit): List<CaptionWord> {
            if (ctxPtr == 0L || loadedPath != model.absolutePath) {
                onProgress("טוען מודל עברית לזיכרון…", 0.09f)
                release()
                ctxPtr = WhisperLib.initContext(model.absolutePath, true)
                if (ctxPtr == 0L) throw TranscriptionException("טעינת המודל נכשלה (חוסר זיכרון או קובץ פגום)")
                loadedPath = model.absolutePath
            }

            val cores = Runtime.getRuntime().availableProcessors()
            // Phones: big cores only. Desktops: use most cores.
            val threads = if (Platform.services.isDesktop) (cores - 1).coerceIn(2, 16) else (cores - 2).coerceIn(2, 6)
            onProgress("מתמלל…", 0.12f)
            // Fast built-in model: greedy decoding, no prompt (it was distilled without prompts).
            // Big model: beam search 2 + prompt for punctuation. Beam 5 was ~2x slower for a tiny gain.
            val rc = WhisperLib.transcribe(
                ctxPtr, pcm, language.code, threads,
                beamSize = if (fastModel) 1 else 2,
                initialPrompt = if (fastModel) null else prompts[language.code],
                listener = WhisperProgressListener { p -> onProgress("מתמלל… $p%", 0.12f + 0.86f * p / 100f) },
            )
            if (rc == -2) throw TranscriptionException("התמלול בוטל")
            if (rc != 0) throw TranscriptionException("התמלול נכשל (קוד $rc)")

            val words = collectWords(ctxPtr, pcm)
            println("$TAG: ${words.size} words")
            return words
    }

    /** Peak-normalizes quiet recordings so the model hears them clearly. */
    fun normalize(pcm: FloatArray) {
        var peak = 0f
        for (s in pcm) { val a = if (s < 0) -s else s; if (a > peak) peak = a }
        if (peak in 1e-4f..0.5f) { val g = 0.9f / peak; for (i in pcm.indices) pcm[i] *= g }
    }

    private class RawWord(val bytes: ByteArrayOutputStream, var start: Long, var end: Long, var dtw: Long = -1)

    private fun collectWords(ptr: Long, pcm: FloatArray): List<CaptionWord> {
        val result = ArrayList<CaptionWord>()
        val segCount = WhisperLib.segmentCount(ptr)
        for (i in 0 until segCount) {
            val segStart = WhisperLib.segmentStartMs(ptr, i)
            val segEnd = WhisperLib.segmentEndMs(ptr, i)
            // Whisper sometimes "hears" text in silence or music. Drop segments with almost no energy.
            if (rmsDb(pcm, segStart, segEnd) < -48.0) continue

            val raw = ArrayList<RawWord>()
            var current: RawWord? = null
            for (j in 0 until WhisperLib.tokenCount(ptr, i)) {
                if (!WhisperLib.tokenIsText(ptr, i, j)) continue
                val bytes = WhisperLib.tokenBytes(ptr, i, j)
                if (bytes.isEmpty()) continue
                val t0 = WhisperLib.tokenStartMs(ptr, i, j)
                val t1 = WhisperLib.tokenEndMs(ptr, i, j)
                val dtw = WhisperLib.tokenDtwMs(ptr, i, j)
                val startsWord = bytes[0] == ' '.code.toByte()
                if (current == null || startsWord) {
                    current = RawWord(ByteArrayOutputStream(), t0, t1, dtw).also { raw.add(it) }
                }
                current.bytes.write(bytes)
                current.end = maxOf(current.end, t1)
            }
            val kept = raw.mapNotNull { w -> cleanWord(decodeUtf8(w.bytes.toByteArray())).takeIf { it.isNotEmpty() }?.let { it to w } }
            // DTW gives the moment each word is spoken; a word lasts until the next one starts.
            val dtwOk = kept.isNotEmpty() && kept.all { it.second.dtw in (segStart - 300)..(segEnd + 300) } &&
                kept.zipWithNext().all { (a, b) -> b.second.dtw >= a.second.dtw }
            val segWords = if (dtwOk) kept.mapIndexed { k, (text, w) ->
                val start = w.dtw.coerceIn(segStart, segEnd)
                val next = kept.getOrNull(k + 1)?.second?.dtw ?: segEnd
                CaptionWord(text, start, maxOf(next.coerceIn(segStart, segEnd), start + 80))
            } else kept.map { (text, w) -> CaptionWord(text, w.start, w.end) }
            result.addAll(fixTimes(segWords, segStart, segEnd))
        }
        return result
    }

    /** Lenient UTF-8 (a word can end in half a Hebrew letter); broken bytes are dropped. JVM refuses an empty replaceWith(). */
    private fun decodeUtf8(bytes: ByteArray): String =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .decode(ByteBuffer.wrap(bytes)).toString().replace("\uFFFD", "")

    private val junk = Regex("""[\[(（].*?[\])）]|♪|♫|�""")

    private fun cleanWord(s: String): String =
        s.replace(junk, "").replace(Regex("\\s+"), " ").trim()

    /** Keeps word times inside their segment, increasing, and never zero-length. */
    private fun fixTimes(words: List<CaptionWord>, segStart: Long, segEnd: Long): List<CaptionWord> {
        if (words.isEmpty()) return words
        val bad = words.any { it.endMs <= it.startMs || it.startMs < segStart - 500 || it.endMs > segEnd + 500 }
        if (bad) {
            // Fall back to spreading the words over the segment by character count.
            val totalChars = words.sumOf { it.text.length }.coerceAtLeast(1)
            var t = segStart.toDouble()
            val span = (segEnd - segStart).coerceAtLeast(200L).toDouble()
            return words.map { w ->
                val d = span * w.text.length / totalChars
                val cw = CaptionWord(w.text, t.toLong(), (t + d).toLong())
                t += d; cw
            }
        }
        var last = segStart
        return words.map { w ->
            val s = w.startMs.coerceIn(last, segEnd)
            val e = w.endMs.coerceIn(s + 60, maxOf(segEnd, s + 60))
            last = s
            CaptionWord(w.text, s, e)
        }
    }

    private fun rmsDb(pcm: FloatArray, startMs: Long, endMs: Long): Double {
        val a = (startMs * SAMPLE_RATE / 1000).toInt().coerceIn(0, pcm.size)
        val b = (endMs * SAMPLE_RATE / 1000).toInt().coerceIn(a, pcm.size)
        if (b - a < 160) return -100.0
        var sum = 0.0
        for (k in a until b) sum += pcm[k] * pcm[k]
        val rms = sqrt(sum / (b - a))
        return if (rms <= 1e-9) -100.0 else 20 * log10(rms)
    }

    /**
     * Short-form style lines: up to 4 words / 24 characters / 2.6 s, breaking after punctuation or pauses.
     */
    fun groupIntoLines(words: List<CaptionWord>): List<CaptionLine> {
        val lines = ArrayList<CaptionLine>()
        var cur = ArrayList<CaptionWord>()
        fun flush() {
            if (cur.isEmpty()) return
            lines.add(CaptionLine(startMs = cur.first().startMs, endMs = cur.last().endMs, text = cur.joinToString(" ") { it.text }, words = cur.toList()))
            cur = ArrayList()
        }
        for (w in words) {
            if (cur.isNotEmpty()) {
                val prev = cur.last()
                val chars = cur.sumOf { it.text.length + 1 } + w.text.length
                val tooLong = cur.size >= 4 || chars > 24 || w.endMs - cur.first().startMs > 2600
                val pause = w.startMs - prev.endMs > 650
                val punct = prev.text.last() in ".,!?:;…"
                if (tooLong || pause || punct) flush()
            }
            cur.add(w)
        }
        flush()
        // Fill tiny gaps so captions don't flicker between lines.
        return lines.mapIndexed { i, l ->
            val next = lines.getOrNull(i + 1)
            if (next != null && next.startMs - l.endMs in 1..300) l.copy(endMs = next.startMs) else l
        }
    }
}
