package il.reelcut.app.audio

import il.reelcut.app.platform.Platform
import kotlinx.coroutines.Dispatchers
import il.reelcut.app.media.WavIO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Voiceovers the user uploaded once and reuses in every project (kept in the app's own storage).
 * Each is stored as 48 kHz mono WAV, with its length and how much of it is speech.
 */
object VoiceLibrary {
    @Serializable
    data class Entry(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val fileName: String,
        val durationMs: Long,
        /** Length after dead-air removal (long pauses cut), estimated on import. */
        val tightMs: Long = durationMs,
        val addedAt: Long = System.currentTimeMillis(),
    )

    private val dir get() = File(Platform.services.dataDir, "voices").apply { mkdirs() }
    private val index get() = File(dir, "index.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()
    private var loaded = false

    fun load(): List<Entry> {
        if (!loaded) {
            _entries.value = runCatching { json.decodeFromString(ListSerializer(Entry.serializer()), index.readText()) }.getOrDefault(emptyList())
                .filter { File(dir, it.fileName).exists() }
            loaded = true
        }
        return _entries.value
    }

    fun file(e: Entry) = File(dir, e.fileName)

    /** Decodes any audio/video file to WAV and adds it to the library. */
    suspend fun import(src: File, name: String = src.nameWithoutExtension): Entry = withContext(Dispatchers.Default) {
        load()
        val pcm = Platform.services.media.decodeAudioMono(src, AudioMixer.SAMPLE_RATE)
        require(pcm.size > AudioMixer.SAMPLE_RATE / 4) { "הקובץ קצר מדי או בלי שמע" }
        val fileName = "vo_${System.currentTimeMillis()}.wav"
        WavIO.write(File(dir, fileName), pcm, AudioMixer.SAMPLE_RATE)
        val tight = runCatching { SilenceRemover.process(pcm, AudioMixer.SAMPLE_RATE).outputMs }.getOrDefault(pcm.size * 1000L / AudioMixer.SAMPLE_RATE)
        val e = Entry(name = name.ifBlank { "וויסאובר" }, fileName = fileName, durationMs = pcm.size * 1000L / AudioMixer.SAMPLE_RATE, tightMs = tight)
        save(_entries.value + e)
        e
    }

    fun rename(id: String, name: String) = save(load().map { if (it.id == id) it.copy(name = name) else it })

    fun delete(id: String) {
        load().firstOrNull { it.id == id }?.let { File(dir, it.fileName).delete() }
        save(_entries.value.filterNot { it.id == id })
    }

    private fun save(list: List<Entry>) {
        _entries.value = list
        runCatching { index.writeText(json.encodeToString(ListSerializer(Entry.serializer()), list)) }
    }
}
