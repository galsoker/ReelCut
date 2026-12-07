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
        Log.i("REELCUT_SELFTEST", "START")
        val f = listOf(File("/data/local/tmp/reelcut_selftest.f32"), File(context.getExternalFilesDir(null), "selftest.f32"))
            .firstOrNull { runCatching { it.canRead() && it.length() > 0 }.getOrDefault(false) }
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val t0 = System.currentTimeMillis()
                val dir = Platform.services.fastModelDir() ?: error("no built-in model")
                // Without a sample (not readable on this device), a short synthetic tone still loads and runs every model.
                val pcm = if (f != null) {
                    val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                    FloatArray(b.remaining() / 4) { b.float }
                } else FloatArray(16000 * 3) { i -> (0.3 * kotlin.math.sin(i * 2 * Math.PI * 220 / 16000) * (if ((i / 4000) % 2 == 0) 1 else 0)).toFloat() }
                Log.i("REELCUT_SELFTEST", "input=${f?.path ?: "synthetic"}")
                Log.i("REELCUT_SELFTEST", "model dir ready after ${System.currentTimeMillis() - t0} ms")
                val engine = Platform.services.createFastEngine(dir, 2)
                Log.i("REELCUT_SELFTEST", "engine loaded after ${System.currentTimeMillis() - t0} ms")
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
