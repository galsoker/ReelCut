package il.reelcut.app.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Optional cloud check with Google Gemini (the user's own API key, stored only on the device).
 * Gemini listens to a segment of audio, reads both local transcripts and returns the words that were spoken,
 * marking the ones it is unsure about. It never gives times: the forced aligner does that from the audio.
 */
class GeminiVerifier(private val apiKey: String, private val model: String = DEFAULT_MODEL) {
    companion object {
        const val DEFAULT_MODEL = "gemini-flash-latest"
        /** Audio is billed at 25 tokens per second (Gemini pricing page). */
        const val TOKENS_PER_SECOND = 25
    }

    data class Result(val words: List<String>, val uncertain: Set<Int>)

    class GeminiException(message: String, val retryable: Boolean) : Exception(message)

    /** @param pcm16k mono 16 kHz audio of the segment (up to ~60 s) */
    fun verify(pcm16k: FloatArray, transcriptA: String, transcriptB: String, language: String = "he"): Result {
        val prompt = buildString {
            append("You are checking an automatic transcription of speech (main language code: $language, Hebrew may contain English words).\n")
            append("Listen to the attached audio. Two speech recognizers produced these transcripts of it:\n")
            append("A: ").append(transcriptA.ifBlank { "(empty)" }).append('\n')
            append("B: ").append(transcriptB.ifBlank { "(empty)" }).append('\n')
            append("Return the exact words that are spoken in the audio, in order. Rules:\n")
            append("- The audio is the source of truth; the transcripts are only hints. Neither is assumed correct.\n")
            append("- Never add words that are not spoken. Keep repeated words. Keep the speaker's own wording and slang.\n")
            append("- Hebrew in Hebrew letters without niqqud; English words in Latin letters; numbers as the speaker says them, written as digits.\n")
            append("- Attach punctuation to the word before it. Do not change words to fix grammar.\n")
            append("- Set u=true for every word you are not confident about.\n")
            append("- Do not output any timestamps.")
        }
        val body = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", prompt) })
                        add(buildJsonObject { putJsonObject("inline_data") { put("mime_type", "audio/wav"); put("data", Base64.getEncoder().encodeToString(wav16(pcm16k))) } })
                    }
                })
            }
            putJsonObject("generationConfig") {
                put("temperature", 0)
                put("responseMimeType", "application/json")
                putJsonObject("responseSchema") {
                    put("type", "OBJECT")
                    putJsonObject("properties") {
                        putJsonObject("words") {
                            put("type", "ARRAY")
                            putJsonObject("items") {
                                put("type", "OBJECT")
                                putJsonObject("properties") {
                                    putJsonObject("w") { put("type", "STRING") }
                                    putJsonObject("u") { put("type", "BOOLEAN") }
                                }
                                put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("w")) })
                            }
                        }
                    }
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("words")) })
                }
            }
        }
        val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            connectTimeout = 20_000; readTimeout = 120_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { Json.parseToJsonElement(text).jsonObject["error"]!!.jsonObject["message"]!!.jsonPrimitive.content }.getOrDefault("HTTP $code")
                throw GeminiException(msg, retryable = code == 429 || code >= 500)
            }
            val root = Json.parseToJsonElement(text).jsonObject
            val answer = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty() }
                ?: throw GeminiException("תשובה ריקה מ-Gemini", retryable = true)
            val words = Json.parseToJsonElement(answer).jsonObject["words"]!!.jsonArray.map { it as JsonObject }
            val list = ArrayList<String>(); val unsure = HashSet<Int>()
            for (w in words) {
                val t = w["w"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (t.isEmpty()) continue
                for (part in t.split(Regex("\\s+"))) {
                    if (w["u"]?.jsonPrimitive?.booleanOrNull == true) unsure.add(list.size)
                    list.add(part)
                }
            }
            return Result(list, unsure)
        } catch (e: java.io.IOException) {
            throw GeminiException("אין חיבור ל-Gemini: ${e.message}", retryable = true)
        } finally { conn.disconnect() }
    }

    /** Calls [verify] with up to 3 attempts on network errors and rate limits. */
    fun verifyWithRetry(pcm16k: FloatArray, a: String, b: String, language: String = "he"): Result {
        var last: GeminiException? = null
        repeat(3) { attempt ->
            try { return verify(pcm16k, a, b, language) } catch (e: GeminiException) {
                last = e; if (!e.retryable) throw e
                Thread.sleep(1500L * (attempt + 1))
            }
        }
        throw last!!
    }

    private fun wav16(pcm: FloatArray): ByteArray {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) data.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size * 2); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1); h.putInt(16000); h.putInt(32000); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcm.size * 2)
        out.write(h.array()); out.write(data.array())
        return out.toByteArray()
    }
}
