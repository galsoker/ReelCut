package il.reelcut.app.engine

import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.asr.ForcedAligner
import il.reelcut.app.asr.WordMerge
import il.reelcut.app.model.AnimIn
import il.reelcut.app.model.AnimOut
import il.reelcut.app.model.BRoll
import il.reelcut.app.model.CaptionPreset
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.model.MusicTrack
import il.reelcut.app.model.Project
import il.reelcut.app.model.Segment
import il.reelcut.app.model.TextBackground
import il.reelcut.app.model.TextLayer
import il.reelcut.app.music.MusicLibrary
import il.reelcut.app.music.MusicSynth
import il.reelcut.app.platform.Platform
import il.reelcut.app.subtitles.PersonalDictionary
import il.reelcut.app.whisper.Transcriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * UGC Auto-Editor (talking head + B-roll). Template from the user's three reference ads:
 *  - speech starts at 0; silences > 0.35 s cut (0.1 s breath kept); "אממ"/stutters/restarted sentences cut
 *  - framing alternates wide / punch-in (115%) every 2.5–4 s at cut points (jump-cut look)
 *  - captions on every word, key word emphasised (UGC_TALK / UGC_ENERGY / UGC_UNBOX)
 *  - B-roll cutaways 1.5–3 s over speech (never in the first 2 s), the talking head's sound continues
 *  - music at 10% of the speech; a hook only if the user wrote one
 */
data class UgcClip(val file: File, val label: String, val keyword: String = "")

data class UgcOptions(
    val bRolls: List<UgcClip> = emptyList(),
    val captionPreset: CaptionPreset = CaptionPreset.UGC_ENERGY,
    val cutSilence: Boolean = true,
    val silenceMs: Long = 350,
    val keepMs: Long = 100,
    val cutFillers: Boolean = true,
    val cutRetakes: Boolean = true,
    val punchIn: Boolean = true,
    /** Clean the talking head's sound (RNNoise) before editing. */
    val cleanVoice: Boolean = true,
    val music: MusicSynth.Spec? = MusicLibrary.tracks.first(),
    val musicVolume: Float = 0.1f,
    val hook: String = "",
    val prompt: String = "",
)

/** Plain-language instructions the editor understands (Hebrew). Anything else is ignored. */
fun parseUgcPrompt(prompt: String, base: UgcOptions): UgcOptions {
    var o = base
    for (raw in prompt.lines()) {
        val l = raw.trim()
        if (l.isEmpty()) continue
        when {
            l.startsWith("הוק:") -> o = o.copy(hook = l.removePrefix("הוק:").trim())
            "בלי מוזיקה" in l -> o = o.copy(music = null)
            "בלי זום" in l -> o = o.copy(punchIn = false)
            "בלי חיתוך" in l || "בלי לחתוך" in l -> o = o.copy(cutSilence = false, cutFillers = false, cutRetakes = false)
            "כתוביות למעלה" in l -> o = o.copy(captionPreset = CaptionPreset.UGC_TALK)
            "כתוביות באמצע" in l || "כתוביות גדולות" in l -> o = o.copy(captionPreset = CaptionPreset.UGC_UNBOX)
            "קצב מהיר" in l -> o = o.copy(silenceMs = 250, keepMs = 70)
            "קצב רגוע" in l -> o = o.copy(silenceMs = 600, keepMs = 150)
            "בלי ניקוי" in l -> o = o.copy(cleanVoice = false)
        }
    }
    return o
}

private val FILLER = Regex("^(א+ה*|א+מ+|א+ם{2,}|ה+מ+|א+הה+|u+m+|u+h+|e+r+m+|h+m+)$")

suspend fun EditorController.buildUgc(raw: UgcOptions, onStage: (String, Float) -> Unit) {
    val opt = parseUgcPrompt(raw.prompt, raw)
    val p0 = project.value ?: return
    checkpoint()
    val dir = projectDir

    // 1. Words + speech map of the talking head
    onStage("מתמלל את הדובר…", 0.02f)
    val modelDir = models.builtIn.value ?: Platform.services.fastModelDir() ?: error("המודל המובנה חסר")
    val engine = Transcriber.obtainFastEngine(modelDir)
    val pcm = withContext(Dispatchers.IO) { Platform.services.media.decodeAudioMono(repo.videoFile(p0), Transcriber.SAMPLE_RATE).also { Transcriber.normalize(it) } }
    val words = FastTranscriber(engine).transcribe(pcm) { f -> onStage("מתמלל את הדובר… ${(f * 100).toInt()}%", 0.02f + 0.33f * f) }
    val speech = ForcedAligner(engine).speech(pcm)
    val srcDur = p0.sourceDurationMs

    // 2. What to remove (source time)
    onStage("חותך שתיקות, היסוסים וחזרות…", 0.4f)
    val remove = ArrayList<LongRange>()
    if (opt.cutFillers) words.filter { FILLER.matches(PersonalDictionary.key(it.text).lowercase()) }.forEach { remove += (it.startMs - 30)..(it.endMs + 30) }
    if (opt.cutRetakes) {
        // stutter: the same word twice in a row → drop the first
        for (i in 0 until words.size - 1) if (WordMerge.norm(words[i].text).let { it.isNotEmpty() && it == WordMerge.norm(words[i + 1].text) } && words[i + 1].startMs - words[i].endMs < 600)
            remove += words[i].startMs..words[i + 1].startMs
        // restarted sentence: the first 3 words come again within 6 s → drop the first attempt
        var i = 0
        while (i + 3 < words.size) {
            val head = words.subList(i, i + 3).map { WordMerge.norm(it.text) }
            val j = (i + 2 until words.size - 2).firstOrNull { k -> words[k].startMs - words[i].startMs < 6000 && words.subList(k, k + 3).map { WordMerge.norm(it.text) } == head }
            if (j != null && j > i) { remove += words[i].startMs..words[j].startMs; i = j } else i++
        }
    }
    // speech regions (keeping a breath), minus removed ranges
    var keep: List<LongRange> = if (opt.cutSilence) speechRanges(speech, opt.silenceMs, opt.keepMs, srcDur) else listOf(0L..srcDur)
    for (r in remove.sortedBy { it.first }) keep = keep.flatMap { k ->
        if (r.last <= k.first || r.first >= k.last) listOf(k) else listOfNotNull((k.first..r.first).takeIf { it.last - it.first >= 120 }, (r.last..k.last).takeIf { it.last - it.first >= 120 })
    }
    if (keep.isEmpty()) keep = listOf(0L..srcDur)

    // 3. Segments with alternating framing (wide / punch-in) every 2.5–4 s
    val segs = ArrayList<Segment>()
    var zoomIn = false
    var sinceSwitch = 0L
    for (k in keep) {
        var a = k.first
        while (a < k.last) {
            val room = k.last - a
            val len = if (opt.punchIn && room > 4500) nearestWordEnd(words, a + 3200, a + 2500, a + 4000) - a else room
            segs += Segment(sourceStartMs = a, sourceEndMs = a + len, zoom = if (opt.punchIn && zoomIn) 1.15f else 1f)
            sinceSwitch += len
            if (opt.punchIn && (sinceSwitch >= 2500 || len >= 2500)) { zoomIn = !zoomIn; sinceSwitch = 0 }
            a += len
        }
    }
    var p = p0.copy(segments = segs)
    if (opt.cleanVoice) {
        onStage("מנקה רעשים מהקול…", 0.5f)
        val raw48 = withContext(Dispatchers.IO) { Platform.services.media.decodeAudioMono(repo.videoFile(p0), il.reelcut.app.audio.AudioMixer.SAMPLE_RATE) }
        val clean = withContext(Dispatchers.Default) { il.reelcut.app.audio.AudioCleaner.clean(raw48, setOf(il.reelcut.app.audio.AudioCleaner.Mode.NOISE)) }
        val name = "clean_${System.currentTimeMillis()}.wav"
        withContext(Dispatchers.IO) { il.reelcut.app.media.WavIO.write(File(dir, name), clean, il.reelcut.app.audio.AudioMixer.SAMPLE_RATE) }
        p = p.copy(cleanedAudio = name, cleanedLabel = "ניקוי רעשים")
    }
    val mapper = TimeMapper(segs)

    // 4. Captions from the words that survived, in the chosen UGC style
    onStage("כתוביות…", 0.55f)
    val kept = words.filter { w -> keep.any { w.startMs >= it.first - 20 && w.endMs <= it.last + 20 } && !FILLER.matches(PersonalDictionary.key(w.text).lowercase()) }
    val (lines, _) = PersonalDictionary.apply(Transcriber.groupIntoLines(kept))
    p = p.copy(captions = lines, captionsEnabled = lines.isNotEmpty(), captionStyle = CaptionStyle.preset(opt.captionPreset))

    // 5. B-roll cutaways over speech (output time)
    val outDur = p.outputDurationMs
    val placed = ArrayList<BRoll>()
    val outWords = kept.mapNotNull { w -> mapper.sourceRangeToOutput(w.startMs, w.endMs).firstOrNull()?.let { r -> w.copy(startMs = r.first, endMs = r.last) } }
    val free = { s: Long, e: Long -> placed.none { s < it.startMs + it.durationMs && e > it.startMs } }
    opt.bRolls.forEachIndexed { i, clip ->
        onStage("מכין B-Roll ${i + 1}/${opt.bRolls.size}…", 0.6f + 0.25f * i / opt.bRolls.size.coerceAtLeast(1))
        val id = java.util.UUID.randomUUID().toString()
        val folder = "broll/$id"
        val n = withContext(Dispatchers.IO) { Platform.services.media.extractFrames(clip.file, 4000, 24f, 720, File(dir, folder)) }
        if (n == 0) return@forEachIndexed
        val clipMs = (n * 1000L / 24).coerceIn(1500, 3000)
        // where: on the keyword if given, else spread evenly over the middle of the ad
        val kw = WordMerge.norm(clip.keyword)
        var start = if (kw.isNotEmpty()) outWords.firstOrNull { WordMerge.norm(it.text).contains(kw) && free(it.startMs, it.startMs + clipMs) }?.startMs else null
        if (start == null) {
            val lo = 2000L; val hi = (outDur - 2500 - clipMs).coerceAtLeast(lo)
            val target = lo + (hi - lo) * (i + 1) / (opt.bRolls.size + 1)
            start = outWords.filter { it.startMs in lo..hi && free(it.startMs, it.startMs + clipMs) }.minByOrNull { kotlin.math.abs(it.startMs - target) }?.startMs
                ?: target.takeIf { free(it, it + clipMs) }
        }
        if (start != null && start + 500 < outDur) placed += BRoll(id = id, label = clip.label, framesDir = folder, frameCount = n, fps = 24f,
            startMs = start.coerceAtLeast(2000).coerceAtMost(outDur - 500), durationMs = minOf(clipMs, outDur - start))
    }
    p = p.copy(bRolls = placed)

    // 6. Hook only if the user wrote one; music at 10%
    val layers = p.textLayers.filterNot { it.id.startsWith("aiad_") }.toMutableList()
    if (opt.hook.isNotBlank()) layers += TextLayer(
        id = "aiad_hook", text = opt.hook.trim(), sizeFraction = 0.04f, color = 0xFF0B0B0C.toInt(),
        background = TextBackground.ROUNDED, backgroundColor = 0xF2FFFFFF.toInt(), shadow = false,
        y = 0.12f, startMs = 0, endMs = minOf(3000L, outDur), animIn = AnimIn.POP, animOut = AnimOut.FADE,
    )
    p = p.copy(textLayers = layers)
    if (opt.music != null) {
        onStage("מוזיקת רקע…", 0.9f)
        val cached = withContext(Dispatchers.Default) { MusicLibrary.renderToFile(opt.music, File(Platform.services.cacheDir, "music")) }
        val target = File(dir, "music_ugc_${System.currentTimeMillis()}.wav")
        withContext(Dispatchers.IO) { cached.copyTo(target, overwrite = true) }
        p = p.copy(music = MusicTrack(libraryId = opt.music.id, title = opt.music.title, fileName = target.name, trackDurationMs = opt.music.durationMs,
            volume = opt.musicVolume, autoDuck = false, duckLevel = 1f, loop = true, fadeOutMs = 1200), extraMusic = emptyList())
    } else p = p.copy(music = null, extraMusic = emptyList())

    onStage("מסיים…", 0.97f)
    val final = p
    update(recordUndo = false) { final }
    seekTo(0)
    say("UGC מוכן: ${segs.size} קטעים, ${placed.size} B-Roll, %.1f שנ' במקום %.1f".format(outDur / 1000.0, p0.outputDurationMs / 1000.0))
}

/** Speech regions of the recording with [keepMs] breath around them; gaps shorter than [silenceMs] are kept. */
private fun speechRanges(sp: ForcedAligner.Speech, silenceMs: Long, keepMs: Long, durMs: Long): List<LongRange> {
    val v = sp.voiced
    val out = ArrayList<LongRange>()
    var i = 0
    while (i < v.size) {
        if (!v[i]) { i++; continue }
        val s = i; while (i < v.size && v[i]) i++
        val a = (s * 20L - keepMs).coerceAtLeast(0); val b = (i * 20L + keepMs).coerceAtMost(durMs)
        if (out.isNotEmpty() && a - out.last().last < silenceMs) out[out.lastIndex] = out.last().first..b else out += a..b
    }
    return out.filter { it.last - it.first >= 150 }
}

/** End of the word nearest to [target] within [lo]..[hi] (so punch-ins switch between words). */
private fun nearestWordEnd(words: List<CaptionWord>, target: Long, lo: Long, hi: Long): Long =
    words.filter { it.endMs in lo..hi }.minByOrNull { kotlin.math.abs(it.endMs - target) }?.endMs?.plus(60) ?: target
