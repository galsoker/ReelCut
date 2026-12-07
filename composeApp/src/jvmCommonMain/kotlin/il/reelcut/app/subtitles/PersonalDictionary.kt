package il.reelcut.app.subtitles

import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Words the user corrected by hand (wrong → right), kept on the device and applied to every new
 * transcription. Brand names, people and slang the model does not know are learned once.
 */
object PersonalDictionary {
    private val file get() = File(Platform.services.dataDir, "dictionary.json")
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val json = Json { prettyPrint = true }
    private val _entries = MutableStateFlow<Map<String, String>>(emptyMap())
    val entries: StateFlow<Map<String, String>> = _entries.asStateFlow()
    private var loaded = false

    @Synchronized
    fun load(): Map<String, String> {
        if (!loaded) {
            _entries.value = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyMap())
            loaded = true
        }
        return _entries.value
    }

    /** Punctuation around a word does not count: "שלום," and "שלום" are the same entry. */
    fun key(word: String) = word.trim().trim { !it.isLetterOrDigit() }

    @Synchronized
    fun learn(wrong: String, right: String) {
        val k = key(wrong)
        val v = right.trim()
        if (k.isEmpty() || v.isEmpty() || k == key(v)) return
        save(load() + (k to v))
    }

    @Synchronized
    fun forget(wrong: String) = save(load() - wrong)

    private fun save(map: Map<String, String>) {
        _entries.value = map
        runCatching { file.parentFile?.mkdirs(); file.writeText(json.encodeToString(serializer, map)) }
    }

    /** Applies the dictionary; the punctuation around the original word is kept. Returns lines + count of fixes. */
    fun apply(lines: List<CaptionLine>): Pair<List<CaptionLine>, Int> {
        val dict = load()
        if (dict.isEmpty()) return lines to 0
        var fixes = 0
        val out = lines.map { line ->
            if (line.words.isEmpty()) return@map line
            var changed = false
            val words = line.words.flatMap { w ->
                val k = key(w.text)
                val repl = dict[k] ?: return@flatMap listOf(w)
                changed = true; fixes++
                val at = w.text.indexOf(k)
                val prefix = if (at >= 0) w.text.substring(0, at) else ""
                val suffix = if (at >= 0) w.text.substring(at + k.length) else ""
                val parts = (prefix + repl + suffix).split(Regex("\\s+")).filter { it.isNotBlank() }
                val total = parts.sumOf { it.length }.coerceAtLeast(1)
                var t = w.startMs
                parts.mapIndexed { i, s ->
                    val end = if (i == parts.lastIndex) w.endMs else t + (w.endMs - w.startMs) * s.length / total
                    CaptionWord(s, t, end).also { t = end }
                }
            }
            if (changed) line.copy(words = words, text = words.joinToString(" ") { it.text }) else line
        }
        return out to fixes
    }
}
