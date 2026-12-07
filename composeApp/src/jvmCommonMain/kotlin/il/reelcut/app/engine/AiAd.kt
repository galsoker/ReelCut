package il.reelcut.app.engine

import il.reelcut.app.asr.FastTranscriber
import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.audio.SilenceRemover
import il.reelcut.app.audio.VoiceLibrary
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.AnimIn
import il.reelcut.app.model.AnimOut
import il.reelcut.app.model.CaptionPreset
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.model.MotionEffects
import il.reelcut.app.model.MusicTrack
import il.reelcut.app.model.Project
import il.reelcut.app.model.TextBackground
import il.reelcut.app.model.TextIcon
import il.reelcut.app.model.TextLayer
import il.reelcut.app.model.VoiceClip
import il.reelcut.app.music.MusicLibrary
import il.reelcut.app.music.MusicSynth
import il.reelcut.app.platform.Platform
import il.reelcut.app.subtitles.PersonalDictionary
import il.reelcut.app.whisper.Transcriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "מודעת AI": one tap turns the clip into a direct-response ad.
 * Rules it follows (what converts on Meta / TikTok / Reels):
 *  - Hook in the first 2–3 seconds, big and readable, above the captions.
 *  - Captions on every word, big, in the middle safe zone, 2–3 words at a time, the spoken word highlighted
 *    (most people watch muted).
 *  - Voice first: the voiceover is cut tight (no dead air), the original sound is muted under it, music sits low
 *    and ducks automatically when someone speaks.
 *  - A clear call to action with a link icon in the last 3 seconds.
 *  - Short: the video is trimmed to the voiceover when it is longer; 15–30 s is the target.
 */
data class AdOptions(
    val voice: VoiceLibrary.Entry?,
    val tightenVoice: Boolean = true,
    val muteOriginal: Boolean = true,
    val captionPreset: CaptionPreset = CaptionPreset.HEADLINE,
    val music: MusicSynth.Spec? = MusicLibrary.tracks.first(),
    val musicVolume: Float = 0.6f,
    val hook: String = "",
    val cta: String = "לפרטים לחצו על הקישור",
    val trimVideoToVoice: Boolean = true,
)

/** What the voiceover would mean for this video, shown before building. */
data class VoiceFit(val voiceMs: Long, val videoMs: Long) {
    val overMs get() = voiceMs - videoMs
    val message: String? get() = when {
        overMs > 300 -> "הוויסאובר ארוך מהסרטון ב-%.1f שנ'. הסוף שלו ייחתך בסוף הסרטון.".format(overMs / 1000.0)
        overMs < -2000 -> "הסרטון ארוך מהוויסאובר ב-%.1f שנ'.".format(-overMs / 1000.0)
        else -> null
    }
}

fun EditorController.voiceFit(e: VoiceLibrary.Entry, tighten: Boolean): VoiceFit? {
    val p = project.value ?: return null
    return VoiceFit(if (tighten) e.tightMs else e.durationMs, p.outputDurationMs)
}

/** Conversion checklist for the current project (shown in the dialog and after building). */
fun adChecklist(p: Project): List<Pair<Boolean, String>> {
    val dur = p.outputDurationMs
    val hook = p.textLayers.any { it.startMs < 1000 && it.endMs >= 1500 }
    val cta = p.textLayers.any { it.endMs >= dur - 500 && it.icon != TextIcon.NONE }
    val caps = p.captionsEnabled && p.captions.isNotEmpty()
    val music = p.allMusic.isNotEmpty()
    return listOf(
        hook to "הוק בשתי השניות הראשונות",
        caps to "כתוביות לכל המילים (רוב הצופים בלי סאונד)",
        cta to "קריאה לפעולה עם קישור ב-3 השניות האחרונות",
        music to "מוזיקת רקע נמוכה שמתנמכת כשמדברים",
        (dur in 8_000..35_000) to "אורך 8–35 שניות (עכשיו %.0f)".format(dur / 1000.0),
    )
}

/** Builds the ad. Reports progress through [onStage]. Undo restores the previous state in one step. */
suspend fun EditorController.buildAiAd(opt: AdOptions, onStage: (String, Float) -> Unit) {
    val p0 = project.value ?: return
    checkpoint()
    val dir = projectDir
    var p = p0

    // 1. Voiceover: copy from the library, cut the dead air, start at 0.
    var voiceFile: File? = null
    var voicePcm48: FloatArray? = null
    if (opt.voice != null) {
        onStage("מכין את הוויסאובר…", 0.05f)
        val wav = withContext(Dispatchers.IO) { WavIO.read(VoiceLibrary.file(opt.voice)) }
        var samples = wav.samples
        if (opt.tightenVoice) samples = withContext(Dispatchers.Default) { SilenceRemover.process(samples, wav.sampleRate).samples.let { if (it.isEmpty()) wav.samples else it } }
        val name = "voice_ad_${System.currentTimeMillis()}.wav"
        voiceFile = File(dir, name)
        withContext(Dispatchers.IO) { WavIO.write(voiceFile, samples, wav.sampleRate) }
        voicePcm48 = samples
        val voiceMs = samples.size * 1000L / wav.sampleRate
        // Shorter voice → the video ends with it (+0.6 s); longer → the voice is cut at the video's end.
        if (opt.trimVideoToVoice && voiceMs + 600 < p.outputDurationMs) p = trimProjectTo(p, voiceMs + 600)
        val dur = minOf(voiceMs, p.outputDurationMs)
        p = p.copy(
            voiceClips = p.voiceClips.filterNot { it.label == "מודעת AI" } + VoiceClip(fileName = name, offsetMs = 0, durationMs = dur, label = "מודעת AI"),
            originalVolume = if (opt.muteOriginal) 0f else 0.25f,
        )
    }

    // 2. Captions: from the voiceover if there is one, else from the video's own speech.
    onStage("מתמלל לכתוביות…", 0.2f)
    val modelDir = models.builtIn.value ?: Platform.services.fastModelDir()
    val mapper = TimeMapper(p.segments)
    var words: List<CaptionWord> = emptyList()
    if (modelDir != null) {
        val engine = Transcriber.obtainFastEngine(modelDir)
        words = if (voicePcm48 != null) {
            val pcm16 = withContext(Dispatchers.Default) { resample48to16(voicePcm48).also { Transcriber.normalize(it) } }
            // voice time = output time (offset 0) → source time for the caption model
            FastTranscriber(engine).transcribe(pcm16) { f -> onStage("מתמלל לכתוביות…", 0.2f + 0.4f * f) }
                .filter { it.startMs < p.outputDurationMs }
                .map { w -> w.copy(startMs = mapper.outputToSource(w.startMs), endMs = mapper.outputToSource(w.endMs.coerceAtMost(p.outputDurationMs - 1))) }
        } else {
            val f = repo.videoFile(p)
            val pcm = withContext(Dispatchers.IO) { Platform.services.media.decodeAudioMono(f, Transcriber.SAMPLE_RATE).also { Transcriber.normalize(it) } }
            FastTranscriber(engine).transcribe(pcm) { fr -> onStage("מתמלל לכתוביות…", 0.2f + 0.4f * fr) }
        }
    }
    val (lines, _) = PersonalDictionary.apply(Transcriber.groupIntoLines(words))
    val style = CaptionStyle.preset(opt.captionPreset)
    p = p.copy(captions = lines, captionsEnabled = lines.isNotEmpty(), captionStyle = style)

    // 3. Hook (first 2.5 s) and call to action (last 3 s).
    onStage("מוסיף הוק וקריאה לפעולה…", 0.7f)
    val dur = p.outputDurationMs
    val hookText = opt.hook.trim().ifBlank { lines.firstOrNull()?.words?.take(5)?.joinToString(" ") { it.text }?.trimEnd(',', '.') ?: "" }
    val layers = p.textLayers.filterNot { it.id.startsWith("aiad_") }.toMutableList()
    if (hookText.isNotBlank()) layers += TextLayer(
        id = "aiad_hook", text = hookText, sizeFraction = 0.058f, color = 0xFF0B0B0C.toInt(),
        background = TextBackground.ROUNDED, backgroundColor = 0xF2FFFFFF.toInt(), shadow = false,
        y = 0.2f, startMs = 0, endMs = minOf(2600L, dur), animIn = AnimIn.POP, animOut = AnimOut.FADE,
    )
    if (opt.cta.isNotBlank() && dur > 4000) layers += TextLayer(
        id = "aiad_cta", text = opt.cta.trim(), sizeFraction = 0.045f, color = 0xFF0B0B0C.toInt(),
        background = TextBackground.ROUNDED, backgroundColor = 0xFFFFFFFF.toInt(), shadow = false,
        y = 0.74f, startMs = (dur - 3000).coerceAtLeast(0), endMs = dur, animIn = AnimIn.POP, animOut = AnimOut.NONE,
        icon = TextIcon.LINK, iconColor = 0xFF0284C7.toInt(),
    )
    p = p.copy(textLayers = layers, motion = MotionEffects(fadeIn = false, fadeOut = true, slowZoom = p.motion.slowZoom))

    // 4. Music: low, looped, ducks under speech, fades out.
    if (opt.music != null) {
        onStage("מוסיף מוזיקת רקע…", 0.8f)
        val cached = withContext(Dispatchers.Default) { MusicLibrary.renderToFile(opt.music, File(Platform.services.cacheDir, "music")) }
        val target = File(dir, "music_ad_${System.currentTimeMillis()}.wav")
        withContext(Dispatchers.IO) { cached.copyTo(target, overwrite = true) }
        p = p.copy(
            music = MusicTrack(libraryId = opt.music.id, title = opt.music.title, fileName = target.name, trackDurationMs = opt.music.durationMs,
                volume = opt.musicVolume, autoDuck = true, duckLevel = 0.3f, loop = true, fadeOutMs = 1500),
            extraMusic = emptyList(),
        )
    }

    onStage("מסיים…", 0.95f)
    val final = p
    update(recordUndo = false) { final }
    seekTo(0)
}

/** Keeps only the first [ms] of the output (drops/trims segments from the end). */
private fun trimProjectTo(p: Project, ms: Long): Project {
    var left = ms
    val segs = ArrayList<il.reelcut.app.model.Segment>()
    for (s in p.segments) {
        if (left <= 0) break
        if (s.durationMs <= left) { segs += s; left -= s.durationMs } else { segs += s.copy(sourceEndMs = s.sourceStartMs + left); left = 0 }
    }
    return if (segs.isEmpty()) p else p.copy(segments = segs)
}

private fun resample48to16(x: FloatArray): FloatArray {
    // 3:1 decimation with a short low-pass (average of 3) – enough for speech recognition
    val n = x.size / 3
    return FloatArray(n) { i -> val k = i * 3; (x[k] + x[k + 1] + x[k + 2]) / 3f }
}
