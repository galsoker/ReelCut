package il.reelcut.app.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File

/** Decodes token ids of a Hugging Face ByteLevel-BPE tokenizer.json (Ozen-v1 uses an 8192-token Hebrew one). */
class ByteLevelTokenizer(tokenizerJson: File) {
    private val idToToken: Map<Int, String>
    val specialIds: Set<Int>
    private val byteOf: Map<Char, Int>
    private val charOf = CharArray(256)
    private val tokenToId: Map<String, Int>
    private val mergeRank: Map<String, Int>

    init {
        val root = Json.parseToJsonElement(tokenizerJson.readText()).jsonObject
        val vocab = root["model"]!!.jsonObject["vocab"]!!.jsonObject
        val map = HashMap<Int, String>(vocab.size * 2)
        for ((tok, id) in vocab) map[id.jsonPrimitive.int] = tok
        val specials = HashSet<Int>()
        root["added_tokens"]?.jsonArray?.forEach { t ->
            val o = t.jsonObject
            val id = o["id"]!!.jsonPrimitive.int
            map[id] = o["content"]!!.jsonPrimitive.content
            if (o["special"]?.jsonPrimitive?.booleanOrNull == true) specials.add(id)
        }
        idToToken = map; specialIds = specials
        tokenToId = HashMap<String, Int>(vocab.size * 2).also { m -> for ((tok, id) in vocab) m[tok] = id.jsonPrimitive.int }
        val merges = root["model"]!!.jsonObject["merges"]?.jsonArray.orEmpty()
        mergeRank = HashMap<String, Int>(merges.size * 2).also { m ->
            merges.forEachIndexed { i, e ->
                val pair = if (e is kotlinx.serialization.json.JsonArray) e.joinToString(" ") { it.jsonPrimitive.content } else e.jsonPrimitive.content
                m[pair] = i
            }
        }
        // GPT-2 bytes_to_unicode table, inverted.
        val bs = ArrayList<Int>()
        bs.addAll(33..126); bs.addAll(161..172); bs.addAll(174..255)
        val cs = ArrayList(bs)
        var n = 0
        for (b in 0..255) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
        byteOf = bs.indices.associate { cs[it].toChar() to bs[it] }
        for (i in bs.indices) charOf[bs[i]] = cs[i].toChar()
    }

    /** GPT-2 pre-tokenizer pattern (the ByteLevel pre-tokenizer with use_regex = true). */
    private val pre = Regex("'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+")

    /** Encodes text to token ids (byte-level BPE), the inverse of [decode]. */
    fun encode(text: String): List<Int> {
        val out = ArrayList<Int>()
        for (m in pre.findAll(text)) {
            val bytes = m.value.toByteArray(Charsets.UTF_8)
            var parts = MutableList(bytes.size) { charOf[bytes[it].toInt() and 0xFF].toString() }
            while (parts.size > 1) {
                var best = -1; var bestRank = Int.MAX_VALUE
                for (i in 0 until parts.size - 1) {
                    val r = mergeRank[parts[i] + " " + parts[i + 1]] ?: continue
                    if (r < bestRank) { bestRank = r; best = i }
                }
                if (best < 0) break
                parts = (parts.subList(0, best) + (parts[best] + parts[best + 1]) + parts.subList(best + 2, parts.size)).toMutableList()
            }
            for (p in parts) tokenToId[p]?.let { out.add(it) }
        }
        return out
    }

    /** Tokens of each word of a sentence (word i is encoded with its leading space, as in running text). */
    fun encodeWords(words: List<String>): List<List<Int>> = words.mapIndexed { i, w -> encode(if (i == 0) w else " $w") }

    /** Raw UTF-8 bytes of one token (a Hebrew letter can be split across two tokens). Special tokens → empty. */
    fun tokenBytes(id: Int): ByteArray {
        if (id in specialIds) return ByteArray(0)
        val tok = idToToken[id] ?: return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        for (ch in tok) { val b = byteOf[ch]; if (b != null) out.write(b) else out.write(ch.toString().toByteArray()) }
        return out.toByteArray()
    }

    fun decode(ids: List<Int>): String {
        val out = java.io.ByteArrayOutputStream()
        for (id in ids) {
            if (id in specialIds) continue
            val tok = idToToken[id] ?: continue
            for (ch in tok) { val b = byteOf[ch]; if (b != null) out.write(b) else out.write(ch.toString().toByteArray()) }
        }
        return out.toByteArray().toString(Charsets.UTF_8).trim()
    }
}
