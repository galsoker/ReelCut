package il.reelcut.app.whisper

/** Called from native code during transcription. [progress] is 0..100. */
fun interface WhisperProgressListener {
    fun onProgress(progress: Int)
}

/**
 * How to load the native library. Set by each platform at startup (Android: System.loadLibrary,
 * desktop: the file from the app resources). Kept outside [WhisperLib]: touching WhisperLib loads the library.
 */
object WhisperLoader {
    @Volatile var load: () -> Unit = { System.loadLibrary("whisper_jni") }
}

/** Thin JNI wrapper around whisper.cpp (see src/main/cpp/whisper_jni.cpp). */
object WhisperLib {
    init {
        WhisperLoader.load()
    }

    /** RNNoise noise suppression on 48 kHz mono audio (mix 1 = fully cleaned). */
    external fun rnnoise(samples: FloatArray, mix: Float): FloatArray

    external fun initContext(modelPath: String, dtw: Boolean): Long
    external fun freeContext(ptr: Long)
    external fun requestAbort(ptr: Long)

    /** Returns 0 on success, -2 if aborted, other values on failure. */
    external fun transcribe(
        ptr: Long,
        samples: FloatArray,
        language: String,
        threads: Int,
        beamSize: Int,
        initialPrompt: String?,
        listener: WhisperProgressListener?,
    ): Int

    external fun segmentCount(ptr: Long): Int
    external fun segmentStartMs(ptr: Long, i: Int): Long
    external fun segmentEndMs(ptr: Long, i: Int): Long
    external fun tokenCount(ptr: Long, i: Int): Int
    external fun tokenIsText(ptr: Long, i: Int, j: Int): Boolean
    external fun tokenBytes(ptr: Long, i: Int, j: Int): ByteArray
    external fun tokenStartMs(ptr: Long, i: Int, j: Int): Long
    external fun tokenEndMs(ptr: Long, i: Int, j: Int): Long
    /** DTW word-level time of a token in ms, or -1. */
    external fun tokenDtwMs(ptr: Long, i: Int, j: Int): Long
    external fun tokenProbability(ptr: Long, i: Int, j: Int): Float
    external fun systemInfo(): String
}
