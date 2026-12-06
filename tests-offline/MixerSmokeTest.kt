import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.*
import il.reelcut.app.music.*
import kotlin.coroutines.*
import kotlin.math.*
fun <T> blocking(block: suspend () -> T): T { var r: Result<T>? = null; block.startCoroutine(Continuation(EmptyCoroutineContext) { r = it }); return r!!.getOrThrow() }
fun rms(a: FloatArray, from: Int, to: Int): Double { var s = 0.0; for (i in from until to) s += a[i]*a[i]; return sqrt(s/(to-from)) }
fun main() {
    val dir = java.io.File("/tmp/t2/proj"); dir.mkdirs()
    val sr = 48000
    // voice: 2s of tone starting at 4s offset
    WavIO.write(java.io.File(dir, "v.wav"), FloatArray(sr*2) { (0.4*sin(2*PI*200*it/sr)).toFloat() }, sr)
    val spec = MusicLibrary.byId("energetic_rise")!!
    val mf = MusicLibrary.renderToFile(spec, dir); mf.copyTo(java.io.File(dir, "music.wav"), true)
    val p = Project(name="t", videoFileName="x.mp4", videoWidth=1080, videoHeight=1920, sourceDurationMs=10000,
        segments=listOf(Segment(sourceStartMs=0, sourceEndMs=10000)),
        voiceClips=listOf(VoiceClip(fileName="v.wav", offsetMs=4000, durationMs=2000)),
        music=MusicTrack(libraryId=spec.id, title=spec.title, fileName="music.wav", trackDurationMs=spec.durationMs, volume=0.4f, duckLevel=0.25f))
    val mix = blocking { AudioMixer.mix(p, dir) }
    val out = WavIO.read(mix.file!!).samples
    println("len=${out.size/sr}s voiceSpeech=${mix.voiceSpeech} any=${mix.anySpeech}")
    // music-only rms 1.5-3.5s vs during voice we subtract voice: compare 7-9s (no voice, should be like 1.5-3.5) 
    println("music rms 1.5-3.5s=%.4f, 7-9s=%.4f, end 9.6-10s (fade)=%.4f".format(rms(out, sr*3/2, sr*7/2), rms(out, sr*7, sr*9), rms(out, sr*96/10, sr*10)))
    // isolate music during voice: subtract known voice
    val musicOnly = FloatArray(sr*2) { i -> out[sr*4 + i] - (0.4*sin(2*PI*200*i/sr)).toFloat() }
    println("music rms during voice=%.4f (expect ~25%% of normal)".format(rms(musicOnly, sr/2, sr*3/2)))
    println("gain original at 5s=${AudioMixer.originalGain(p, mix.voiceSpeech, 5000)} at 8s=${AudioMixer.originalGain(p, mix.voiceSpeech, 8000)}")
}
