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
        // GPT-2 bytes_to_unicode table, inverted.
        val bs = ArrayList<Int>()
        bs.addAll(33..126); bs.addAll(161..172); bs.addAll(174..255)
        val cs = ArrayList(bs)
        var n = 0
        for (b in 0..255) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
        byteOf = bs.indices.associate { cs[it].toChar() to bs[it] }
    }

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
