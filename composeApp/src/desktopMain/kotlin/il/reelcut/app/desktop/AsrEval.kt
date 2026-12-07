package il.reelcut.app.desktop

import il.reelcut.app.asr.AccuratePipeline
import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.asr.ForcedAligner
import il.reelcut.app.asr.OzenEngine
import il.reelcut.app.asr.WordMerge
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.platform.Platform
import il.reelcut.app.whisper.SpeechLanguage
import il.reelcut.app.whisper.Transcriber
import il.reelcut.app.whisper.WhisperLib
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * CI evaluation of the transcription + alignment pipeline on real audio files.
 * Args: modelDir manifest.json [turboModel.bin] [report.md]
 * manifest: [{"name","category","audio": f32 16 kHz path, "ref": text, "words": [{"w","s","e"}] (optional, ms), "bpe": [ids] (optional)}]
 */
fun main(args: Array<String>) {
    Platform.services = DesktopPlatform()
    il.reelcut.app.whisper.WhisperLoader.load = { System.load((DesktopPaths.whisperLibrary() ?: error("no whisper lib")).absolutePath) }
    val engine = OzenEngine(File(args[0]), 4)
    val manifest = Json.parseToJsonElement(File(args[1]).readText()).jsonArray
    val turbo = args.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    val reportFile = File(args.getOrNull(3) ?: "asr-report.md")
    println("EVAL: ${manifest.size} samples, turbo=${turbo?.name ?: "none"}")

    class Dev(val start: MutableList<Long> = ArrayList(), val end: MutableList<Long> = ArrayList(), val signed: MutableList<Long> = ArrayList())
    val devs = linkedMapOf("Ozen (זמני פענוח)" to Dev(), "Turbo (DTW של whisper.cpp)" to Dev(), "סופי (מנועים + יישור כפוי)" to Dev(), "יישור כפוי על הטקסט הנכון" to Dev())
    val werSum = linkedMapOf("Ozen" to 0.0, "Turbo" to 0.0, "משולב" to 0.0)
    val refWords = linkedMapOf("Ozen" to 0, "Turbo" to 0, "משולב" to 0)
    val rows = StringBuilder()
    var bpeOk = 0; var bpeTotal = 0
    var audioSec = 0.0; var timeOzen = 0L; var timeTurbo = 0L; var timePipe = 0L

    fun timing(dev: Dev, hyp: List<CaptionWord>, ref: List<Triple<String, Long, Long>>) {
        for (op in WordMerge.align(ref.map { it.first }, hyp.map { it.text })) if (op is WordMerge.Same) {
            dev.start.add(abs(hyp[op.b].startMs - ref[op.a].second)); dev.end.add(abs(hyp[op.b].endMs - ref[op.a].third)); dev.signed.add(hyp[op.b].startMs - ref[op.a].second)
        }
    }

    for (s in manifest) {
        val o = s.jsonObject
        val name = o["name"]!!.jsonPrimitive.content
        val cat = o["category"]?.jsonPrimitive?.content ?: ""
        val ref = o["ref"]!!.jsonPrimitive.content
        val refList = ref.split(Regex("\\s+")).filter { it.isNotBlank() }
        val b = ByteBuffer.wrap(File(o["audio"]!!.jsonPrimitive.content).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val pcm = FloatArray(b.remaining() / 4) { b.float }
        Transcriber.normalize(pcm)
        val sec = pcm.size / 16000.0; audioSec += sec
        val truth = o["words"]?.jsonArray?.map { w -> w.jsonObject.let { Triple(it["w"]!!.jsonPrimitive.content, it["s"]!!.jsonPrimitive.long, it["e"]!!.jsonPrimitive.long) } }

        o["bpe"]?.jsonArray?.let { exp ->
            bpeTotal++
            val got = engine.tokenizer.encode(ref)
            if (got == exp.map { it.jsonPrimitive.int }) bpeOk++ else println("BPE MISMATCH $name: kotlin=${got.take(12)} hf=${exp.take(12)}")
        }

        var t0 = System.nanoTime()
        val oz = runBlocking { FastTranscriber(engine).transcribe(pcm) {} }
        timeOzen += (System.nanoTime() - t0) / 1_000_000
        val werOz = WordMerge.wer(refList, oz.map { it.text })
        werSum["Ozen"] = werSum["Ozen"]!! + werOz * refList.size; refWords["Ozen"] = refWords["Ozen"]!! + refList.size

        var tu: List<CaptionWord> = emptyList(); var werTu = Double.NaN
        if (turbo != null) {
            t0 = System.nanoTime()
            tu = runBlocking { Transcriber.transcribeWords(pcm, turbo, SpeechLanguage.HEBREW) { _, _ -> } }
            timeTurbo += (System.nanoTime() - t0) / 1_000_000
            werTu = WordMerge.wer(refList, tu.map { it.text })
            werSum["Turbo"] = werSum["Turbo"]!! + werTu * refList.size; refWords["Turbo"] = refWords["Turbo"]!! + refList.size
        }

        t0 = System.nanoTime()
        val rep = runBlocking { AccuratePipeline(engine, null).run(pcm, name, AccuratePipeline.Options(turbo, null)) { _, _ -> } }
        timePipe += (System.nanoTime() - t0) / 1_000_000
        val werFin = WordMerge.wer(refList, rep.words.map { it.text })
        werSum["משולב"] = werSum["משולב"]!! + werFin * refList.size; refWords["משולב"] = refWords["משולב"]!! + refList.size

        if (truth != null) {
            timing(devs.getValue("Ozen (זמני פענוח)"), oz, truth)
            if (tu.isNotEmpty()) timing(devs.getValue("Turbo (DTW של whisper.cpp)"), tu, truth)
            timing(devs.getValue("סופי (מנועים + יישור כפוי)"), rep.words, truth)
            // Aligner alone: the correct words, spread evenly over the speech (no timing hints), then aligned.
            val aligner = ForcedAligner(engine); val sp = aligner.speech(pcm)
            val v = sp.voiced; val first = v.indexOfFirst { it }.coerceAtLeast(0); val last = v.indexOfLast { it }.coerceAtLeast(first + 1)
            val span = (last - first) * 20L / truth.size.coerceAtLeast(1)
            val rough = truth.mapIndexed { i, t -> CaptionWord(t.first, first * 20L + i * span, first * 20L + (i + 1) * span) }
            val fa = runBlocking { aligner.align(pcm, rough, sp) }
            timing(devs.getValue("יישור כפוי על הטקסט הנכון"), fa, truth)
        }
        val line = "| $name | $cat | ${"%.1f".format(sec)} | ${pct(werOz)} | ${if (werTu.isNaN()) "—" else pct(werTu)} | ${pct(werFin)} | ${rep.flagged} |"
        rows.appendLine(line)
        println("EVAL $line")
        println("   REF: $ref")
        println("   OZN: ${oz.joinToString(" ") { it.text }}")
        if (tu.isNotEmpty()) println("   TRB: ${tu.joinToString(" ") { it.text }}")
        println("   FIN: ${rep.words.joinToString(" ") { "${it.text}[${it.startMs}-${it.endMs}]" + (it.flag?.let { f -> "{$f}" } ?: "") }}")
        truth?.let { println("   TRUTH: ${it.joinToString(" ") { t -> "${t.first}[${t.second}-${t.third}]" }}") }
    }

    val md = StringBuilder()
    md.appendLine("# ReelCut – מדידת תמלול וסנכרון").appendLine()
    md.appendLine("שמע: ${"%.1f".format(audioSec)} שניות ב-${manifest.size} קטעים. מודל גדול: ${turbo?.name ?: "לא נבדק"}.").appendLine()
    md.appendLine("## אחוז שגיאות במילים (WER)").appendLine()
    md.appendLine("| מנוע | WER |").appendLine("|---|---|")
    for ((k, v) in werSum) if (refWords[k]!! > 0) md.appendLine("| $k | ${pct(v / refWords[k]!!)} |")
    md.appendLine().appendLine("## דיוק זמנים (רק בקטעים עם זמני אמת)").appendLine()
    md.appendLine("| שיטה | מילים | סטייה חציונית בהתחלה | בסוף | הטיה ממוצעת | התחלה עד 50ms | עד 100ms | עד 200ms |").appendLine("|---|---|---|---|---|---|---|---|")
    for ((k, d) in devs) if (d.start.isNotEmpty()) {
        md.appendLine("| $k | ${d.start.size} | ${median(d.start)}ms | ${median(d.end)}ms | ${d.signed.average().toLong()}ms | ${within(d.start, 50)} | ${within(d.start, 100)} | ${within(d.start, 200)} |")
    }
    md.appendLine().appendLine("## זמן עיבוד (מעבד של שרת CI, 4 ליבות)").appendLine()
    md.appendLine("- Ozen: ${timeOzen} ms (פי ${"%.0f".format(audioSec * 1000 / timeOzen.coerceAtLeast(1))} ממהירות השמע)")
    if (turbo != null) md.appendLine("- Turbo: ${timeTurbo} ms (פי ${"%.1f".format(audioSec * 1000 / timeTurbo.coerceAtLeast(1))})")
    md.appendLine("- כל התהליך (כולל יישור, בלי Gemini): ${timePipe} ms")
    if (bpeTotal > 0) md.appendLine().appendLine("טוקנייזר: $bpeOk/$bpeTotal משפטים זהים לספריית HF tokenizers.")
    md.appendLine().appendLine("## לפי קטע").appendLine()
    md.appendLine("| קטע | סוג | שניות | Ozen | Turbo | משולב | לבדיקה |").appendLine("|---|---|---|---|---|---|---|")
    md.append(rows)
    reportFile.writeText(md.toString())
    println(md)
    engine.close()
}

private fun pct(x: Double) = "%.1f%%".format(x * 100)
private fun median(l: List<Long>) = l.sorted()[l.size / 2]
private fun within(l: List<Long>, ms: Long) = "%.0f%%".format(100.0 * l.count { it <= ms } / l.size)
