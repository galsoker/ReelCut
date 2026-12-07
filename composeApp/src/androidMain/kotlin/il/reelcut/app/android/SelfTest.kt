package il.reelcut.app.android

import android.content.Context
import android.util.Log
import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.platform.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * CI check on an emulator, with the real (minified) release build: transcribes selftest.f32 from the
 * app's own external files folder and logs the result under the tag REELCUT_SELFTEST.
 * Runs only when CI starts the app with the extra and has pushed that file; otherwise nothing happens.
 */
object SelfTest {
    fun run(context: Context) {
        val f = File(context.getExternalFilesDir(null), "selftest.f32")
        if (!f.exists()) { Log.i("REELCUT_SELFTEST", "NO_FILE ${f.path}"); return }
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val t0 = System.currentTimeMillis()
                val dir = Platform.services.fastModelDir() ?: error("no built-in model")
                val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                val pcm = FloatArray(b.remaining() / 4) { b.float }
                val engine = Platform.services.createFastEngine(dir, 2)
                val ft = FastTranscriber(engine)
                val words = ft.transcribe(pcm) {}
                engine.close()
                Log.i("REELCUT_SELFTEST", "OK words=${words.size} aligned=${ft.alignedChunks}/${ft.totalChunks} ms=${System.currentTimeMillis() - t0} text=" +
                    words.joinToString(" ") { "${it.text}[${it.startMs}-${it.endMs}]" })
            } catch (t: Throwable) {
                Log.e("REELCUT_SELFTEST", "FAIL ${t::class.java.name}: ${t.message}", t)
            }
        }
    }
}
