package il.reelcut.app.desktop

import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.asr.OzenEngine
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** CI check: transcribes a 16 kHz float32 file with the app's own fast engine. Args: modelDir audio.f32 */
fun main(args: Array<String>) {
    val b = ByteBuffer.wrap(File(args[1]).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val pcm = FloatArray(b.remaining() / 4) { b.float }
    val engine = OzenEngine(File(args[0]), 4)
    // 1) Engine alone on the whole clip: must equal the PyTorch reference printed by the model job.
    engine.debugSteps = 4
    val direct = engine.tokenizer.decode(engine.decode(il.reelcut.app.asr.MelFeatures().compute(pcm), 200))
    println("KOTLIN DIRECT (must match REFERENCE): $direct")
    engine.debugSteps = 0
    val t0 = System.nanoTime()
    val words = runBlocking { FastTranscriber(engine).transcribe(pcm) {} }
    val ms = (System.nanoTime() - t0) / 1_000_000
    println("KOTLIN ENGINE: " + words.joinToString(" ") { it.text })
    println("KOTLIN WORDS: " + words.joinToString(" ") { "${it.text}[${it.startMs}-${it.endMs}]" })
    println("KOTLIN TIME: ${ms} ms for ${pcm.size / 16} ms of audio")
    engine.close()
}
