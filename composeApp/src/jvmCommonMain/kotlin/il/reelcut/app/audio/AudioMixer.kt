package il.reelcut.app.audio

import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.media.Resampler
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.exp
import kotlin.math.tanh

/**
 * Builds the "background" track that plays over the original video audio, at 48 kHz mono:
 * all voiceover clips + background music (trimmed, looped, faded, auto-ducked under speech).
 * The same file feeds the preview and the export on both platforms.
 */
object AudioMixer {
    const val SAMPLE_RATE = 48_000

    data class Mix(
        val file: File?,
        /** Where the voiceover speaks (output time). Used to duck the original audio. */
        val voiceSpeech: List<LongRange>,
        /** Voiceover + speech in the original video (from captions). Used to duck the music. */
        val anySpeech: List<LongRange>,
    )

    suspend fun mix(project: Project, projectDir: File): Mix = withContext(Dispatchers.IO) {
        val out = File(projectDir, "background_mix.wav")
        val totalMs = project.outputDurationMs
        val voiceSpeech = ArrayList<LongRange>()
        if (project.voiceClips.isEmpty() && project.allMusic.isEmpty() && project.cleanedAudio == null) {
            out.delete(); return@withContext Mix(null, emptyList(), emptyList())
        }
        val buffer = FloatArray((totalMs * SAMPLE_RATE / 1000).toInt().coerceAtLeast(1))

        for (clip in project.voiceClips) {
            val f = File(projectDir, clip.fileName)
            if (!f.exists()) continue
            val full = read48k(f)
            val from = (clip.trimStartMs * SAMPLE_RATE / 1000).toInt().coerceIn(0, full.size)
            val to = (from + clip.durationMs * SAMPLE_RATE / 1000).toInt().coerceIn(from, full.size)
            val wav = full.copyOfRange(from, to)
            val start = (clip.offsetMs * SAMPLE_RATE / 1000).toInt()
            val edge = minOf(SAMPLE_RATE / 100, wav.size / 2)   // 10 ms fades: no clicks at cut points
            for (i in wav.indices) {
                val k = start + i
                val fade = if (edge > 0) minOf(1f, i.toFloat() / edge, (wav.size - 1 - i).toFloat() / edge) else 1f
                if (k in buffer.indices) buffer[k] += wav[i] * clip.gain * fade
            }
            VoiceActivity.detect(wav, SAMPLE_RATE).forEach { r ->
                val a = r.first + clip.offsetMs
                if (a < totalMs) voiceSpeech.add(a..minOf(r.last + clip.offsetMs, totalMs))
            }
        }
        val voice = merge(voiceSpeech)
        val anySpeech = merge(voice + originalSpeech(project))

        // Cleaned original sound replaces the video's own audio: copied clip by clip (source → output time).
        project.cleanedAudio?.let { name ->
            val f = File(projectDir, name)
            if (f.exists()) {
                val src = read48k(f)
                var outPos = 0L
                for (seg in project.segments) {
                    val a = (seg.sourceStartMs * SAMPLE_RATE / 1000).toInt(); val b = (seg.sourceEndMs * SAMPLE_RATE / 1000).toInt().coerceAtMost(src.size)
                    val o = (outPos * SAMPLE_RATE / 1000).toInt()
                    val edge = SAMPLE_RATE / 200   // 5 ms crossfade at cuts
                    for (i in 0 until (b - a).coerceAtLeast(0)) {
                        val k = o + i
                        if (k !in buffer.indices) break
                        val fade = minOf(1f, i.toFloat() / edge, (b - a - 1 - i).toFloat() / edge)
                        val g = baseOriginalGain(project, voice, k * 1000L / SAMPLE_RATE)
                        buffer[k] += src[a + i] * g * fade
                    }
                    outPos += seg.durationMs
                }
            }
        }

        for (m in project.allMusic) {
            val f = File(projectDir, m.fileName)
            if (f.exists()) addMusic(buffer, read48k(f), m, anySpeech, totalMs)
        }
        for (i in buffer.indices) {
            val s = buffer[i]
            if (s > 0.9f || s < -0.9f) buffer[i] = tanh(s.toDouble()).toFloat() // soft limiter
        }
        WavIO.write(out, buffer, SAMPLE_RATE)
        Mix(out, voice, anySpeech)
    }

    private fun read48k(f: File): FloatArray {
        val w = WavIO.read(f)
        return if (w.sampleRate == SAMPLE_RATE) w.samples else Resampler.resample(w.samples, w.sampleRate, SAMPLE_RATE)
    }

    /** Speech in the original video, from the captions (mapped to output time), if the original is audible. */
    fun originalSpeech(project: Project): List<LongRange> {
        if (project.originalVolume < 0.05f || project.captions.isEmpty()) return emptyList()
        val mapper = TimeMapper(project.segments)
        return project.captions.flatMap { mapper.sourceRangeToOutput(it.startMs, it.endMs) }
    }

    private fun addMusic(buffer: FloatArray, track: FloatArray, m: il.reelcut.app.model.MusicTrack, speech: List<LongRange>, totalMs: Long) {
        if (track.isEmpty()) return
        val from = (m.startInTrackMs * SAMPLE_RATE / 1000).toInt().coerceIn(0, track.size - 1)
        val to = ((m.endInTrackMs ?: (track.size * 1000L / SAMPLE_RATE)) * SAMPLE_RATE / 1000).toInt().coerceIn(from + 1, track.size)
        val len = to - from
        val fadeIn = SAMPLE_RATE * 3 / 10
        val fadeOut = (m.fadeOutMs * SAMPLE_RATE / 1000).toInt().coerceAtLeast(1)
        val block = SAMPLE_RATE / 100
        val attack = 1 - exp(-1.0 / (0.08 * 100)).toFloat()   // per 10 ms block
        val release = 1 - exp(-1.0 / (0.35 * 100)).toFloat()
        var duck = 1f
        var target = 1f
        val start = (m.offsetMs * SAMPLE_RATE / 1000).toInt().coerceAtLeast(0)
        val room = (buffer.size - start).coerceAtLeast(0)
        val wanted = m.lengthMs?.let { (it * SAMPLE_RATE / 1000).toInt() } ?: if (m.loop) room else len
        val end = minOf(room, if (m.loop) wanted else minOf(wanted, len))
        for (i in 0 until end) {
            if (i % block == 0) {
                val t = (start + i) * 1000L / SAMPLE_RATE
                target = if (m.autoDuck && speech.any { t in (it.first - 150)..(it.last + 250) }) m.duckLevel else 1f
                duck += (target - duck) * (if (target < duck) attack else release)
            }
            val src = track[from + (i % len)]
            var g = m.volume * duck
            if (i < fadeIn) g *= i.toFloat() / fadeIn
            if (i > end - fadeOut) g *= ((end - i).toFloat() / fadeOut).coerceIn(0f, 1f)
            // Smooth the loop seam with a 20 ms fade at the loop point.
            val posInLoop = i % len
            val seam = SAMPLE_RATE / 50
            if (m.loop && len > 4 * seam) {
                if (posInLoop < seam && i >= len) g *= posInLoop.toFloat() / seam
                if (posInLoop > len - seam) g *= (len - posInLoop).toFloat() / seam
            }
            buffer[start + i] += src * g
        }
    }

    /** Gain for the ORIGINAL video audio at an output time: user volume × ducking under the voiceover. */
    fun originalGain(project: Project, voiceSpeech: List<LongRange>, outputMs: Long): Float =
        if (project.cleanedAudio != null) 0f else baseOriginalGain(project, voiceSpeech, outputMs)

    private fun baseOriginalGain(project: Project, voiceSpeech: List<LongRange>, outputMs: Long): Float {
        val base = project.originalVolume
        if (!project.duckingEnabled || voiceSpeech.isEmpty()) return base
        val speaking = voiceSpeech.any { outputMs in (it.first - 120)..(it.last + 120) }
        return if (speaking) base * project.duckLevel else base
    }

    fun merge(r: List<LongRange>): List<LongRange> {
        if (r.isEmpty()) return r
        val sorted = r.sortedBy { it.first }
        val out = ArrayList<LongRange>()
        var cur = sorted[0]
        for (x in sorted.drop(1)) {
            cur = if (x.first <= cur.last + 200) cur.first..maxOf(cur.last, x.last) else { out.add(cur); x }
        }
        out.add(cur)
        return out
    }
}
