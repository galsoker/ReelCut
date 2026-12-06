package il.reelcut.app.whisper

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads (once) the speech-recognition model; after that transcription is fully offline.
 * Same code on Android and desktop. Interrupted downloads resume where they stopped (HTTP Range).
 *
 * Default: ivrit.ai Whisper large-v3-turbo fine-tuned for Hebrew (Apache-2.0), q8_0.
 */
class ModelManager(private val dir: File) {

    data class ModelSpec(val id: String, val fileName: String, val url: String, val approxBytes: Long, val title: String)

    sealed interface State {
        data object Missing : State
        data class Downloading(val progress: Float, val downloadedBytes: Long, val totalBytes: Long) : State
        data class Ready(val file: File, val title: String) : State
        data class Failed(val message: String) : State
    }

    companion object {
        val IVRIT_TURBO_Q8 = ModelSpec(
            "ivrit_turbo_q8", "ggml-ivrit-turbo-q8_0.bin",
            "https://huggingface.co/linkstar612/polyvox-whisper-ggml/resolve/main/ggml-ivrit-he-turbo-q8_0.bin",
            874_000_000L, "ivrit.ai Turbo (q8) – עברית מדויקת",
        )
        val IVRIT_TURBO_F16 = ModelSpec(
            "ivrit_turbo_f16", "ggml-ivrit-turbo-f16.bin",
            "https://huggingface.co/ivrit-ai/whisper-large-v3-turbo-ggml/resolve/main/ggml-model.bin",
            1_620_000_000L, "ivrit.ai Turbo (רשמי, f16) – כבד",
        )
        const val CUSTOM_FILE = "ggml-custom.bin"
        private val GGML_MAGIC = byteArrayOf(0x6c, 0x6d, 0x67, 0x67)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Folder of the FAST built-in model (Ozen-v1 ONNX, ~70 MB) shipped with the app. */
    private val _builtIn = MutableStateFlow<File?>(null)
    val builtIn: StateFlow<File?> = _builtIn
    fun setBuiltIn(f: File?) { _builtIn.value = f }
    private var job: Job? = null
    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state

    init { dir.mkdirs(); refresh() }

    fun refresh() {
        if (job?.isActive == true) return
        _state.value = readyModel()?.let { State.Ready(it.first, it.second) } ?: State.Missing
    }

    fun readyModel(): Pair<File, String>? = listOf(
        File(dir, CUSTOM_FILE) to "מודל מותאם אישית",
        File(dir, IVRIT_TURBO_Q8.fileName) to IVRIT_TURBO_Q8.title,
        File(dir, IVRIT_TURBO_F16.fileName) to IVRIT_TURBO_F16.title,
    ).firstOrNull { isValidModel(it.first) }

    fun isValidModel(f: File): Boolean {
        if (!f.exists() || f.length() < 30_000_000L) return false
        return runCatching { FileInputStream(f).use { s -> val b = ByteArray(4); s.read(b) == 4 && b.contentEquals(GGML_MAGIC) } }.getOrDefault(false)
    }

    fun startDownload(spec: ModelSpec = IVRIT_TURBO_Q8) {
        if (job?.isActive == true) return
        job = scope.launch {
            val part = File(dir, spec.fileName + ".part")
            try {
                var done = if (part.exists()) part.length() else 0L
                val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000; readTimeout = 60_000
                    if (done > 0) setRequestProperty("Range", "bytes=$done-")
                }
                val code = conn.responseCode
                if (code == 200) done = 0L // server ignored Range: start over
                else if (code != 206) throw IllegalStateException("HTTP $code")
                val total = done + conn.contentLengthLong.let { if (it > 0) it else spec.approxBytes - done }
                RandomAccessFile(part, "rw").use { out ->
                    out.setLength(done); out.seek(done)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(1 shl 16)
                        var lastEmit = 0L
                        while (isActive) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (done - lastEmit > 2_000_000) { lastEmit = done; _state.value = State.Downloading(done.toFloat() / total, done, total) }
                        }
                    }
                }
                if (!isActive) return@launch
                val target = File(dir, spec.fileName)
                target.delete(); part.renameTo(target)
                if (isValidModel(target)) _state.value = State.Ready(target, spec.title)
                else { target.delete(); _state.value = State.Failed("הקובץ שהורד אינו מודל תקין") }
            } catch (e: Exception) {
                _state.value = State.Failed("ההורדה נעצרה (${e.message}). לחיצה נוספת תמשיך מאותה נקודה.")
            }
        }
        _state.value = State.Downloading(0f, 0, spec.approxBytes)
    }

    fun cancelDownload() { job?.cancel(); job = null; refresh() }

    /** Installs a ggml model file the user already has (fully offline). */
    suspend fun importModel(file: File, onProgress: (Float) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val target = File(dir, CUSTOM_FILE)
        val tmp = File(dir, "$CUSTOM_FILE.tmp")
        val total = file.length().coerceAtLeast(1)
        file.inputStream().use { input -> tmp.outputStream().use { out ->
            val buf = ByteArray(1 shl 20); var copied = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); copied += n; onProgress(copied.toFloat() / total) }
        } }
        if (!isValidModel(tmp)) { tmp.delete(); return@withContext false }
        target.delete(); tmp.renameTo(target)
        refresh(); true
    }
}
