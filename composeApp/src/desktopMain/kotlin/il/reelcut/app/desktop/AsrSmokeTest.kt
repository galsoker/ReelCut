package il.reelcut.app.desktop

import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.asr.OzenEngine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
    // 2) Word timing: 3 phrases separated by 0.6 s of silence; each word must fall inside a phrase.
    val gaps = args.getOrNull(2)?.let { File(it) }?.takeIf { it.exists() }
    if (gaps != null) {
        val g = ByteBuffer.wrap(gaps.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val gp = FloatArray(g.remaining() / 4) { g.float }
        val spec = kotlinx.serialization.json.Json.parseToJsonElement(File(gaps.path.removeSuffix(".f32") + ".json").readText()).jsonObject
        val spans = spec["spans_ms"]!!.jsonArray.map { a -> a.jsonArray.let { it[0].jsonPrimitive.long to it[1].jsonPrimitive.long } }
        val ft = FastTranscriber(engine)
        val gw = runBlocking { ft.transcribe(gp) {} }
        println("TIMING ALIGNED CHUNKS: ${ft.alignedChunks}/${ft.totalChunks}")
        val perPhrase = spans.map { (a, b) -> gw.count { w -> (w.startMs + w.endMs) / 2 in (a - 200)..(b + 200) } }
        println("TIMING WORDS PER PHRASE: $perPhrase (expected ${spec["words_per_phrase"]})")
        println("TIMING WORDS: " + gw.joinToString(" ") { "${it.text}[${it.startMs}-${it.endMs}]" })
        println("TIMING PHRASES: $spans")
        val tol = 200L
        val bad = gw.filter { w -> val mid = (w.startMs + w.endMs) / 2; spans.none { (a, b) -> mid in (a - tol)..(b + tol) } }
        val crossing = gw.filter { w -> spans.none { (a, b) -> w.startMs >= a - tol && w.endMs <= b + tol } }
        println("TIMING: ${gw.size} words, ${bad.size} outside phrases, ${crossing.size} crossing a pause")
        if (gw.isEmpty() || bad.size > gw.size / 5) { System.err.println("TIMING CHECK FAILED"); kotlin.system.exitProcess(1) }
    }
    engine.close()
    // 3) Background removal model loads and runs in ONNX Runtime (same version as the app)
    val seg = File(File(args[0]).parentFile, "seg/modnet.onnx")
    if (seg.exists()) {
        val m = il.reelcut.app.ai.OnnxMatting(seg, 4)
        val w = 288; val h = 512
        val t0 = System.nanoTime()
        val a = m.alpha(FloatArray(3 * w * h) { -0.2f }, w, h)
        println("MATTING: ${a.size} values (expected ${w * h}) in ${(System.nanoTime() - t0) / 1_000_000} ms, range ${a.minOrNull()}..${a.maxOrNull()}")
        m.close()
        if (a.size != w * h) { System.err.println("MATTING CHECK FAILED"); kotlin.system.exitProcess(1) }
    } else println("MATTING: model not found at $seg")
}
