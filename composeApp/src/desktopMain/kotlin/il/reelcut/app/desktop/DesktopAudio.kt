package il.reelcut.app.desktop

import il.reelcut.app.media.GrowableFloats
import il.reelcut.app.media.WavIO
import il.reelcut.app.platform.AudioPreview
import il.reelcut.app.platform.VoiceRecorderService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

val PCM48_MONO = AudioFormat(48_000f, 16, 1, true, false)

/** Microphone recording with Java Sound (48 kHz mono). Noise reduction runs afterwards in shared code. */
class DesktopRecorder : VoiceRecorderService {
    override val sampleRate = 48_000
    @Volatile override var level = 0f; private set
    @Volatile private var stop = false
    override fun stop() { stop = true }

    override suspend fun record(): FloatArray = withContext(Dispatchers.IO) {
        stop = false
        val line = AudioSystem.getTargetDataLine(PCM48_MONO)
        line.open(PCM48_MONO, 48_000 / 5 * 2)
        line.start()
        val out = GrowableFloats(48_000 * 30)
        val buf = ByteArray(1920)
        try {
            while (coroutineContext.isActive && !stop) {
                val n = line.read(buf, 0, buf.size)
                var sum = 0.0
                var k = 0
                while (k + 1 < n) {
                    val s = ((buf[k + 1].toInt() shl 8) or (buf[k].toInt() and 0xFF)).toShort() / 32768f
                    out.add(s); sum += s * s; k += 2
                }
                if (n > 0) level = sqrt(sum / (n / 2)).toFloat()
            }
        } finally { line.stop(); line.close(); level = 0f }
        out.toArray()
    }
}

/** Plays one WAV file (music library preview). */
class DesktopAudioPreview : AudioPreview {
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing
    @Volatile private var thread: Thread? = null

    override fun play(file: File, startMs: Long) {
        stop()
        val t = Thread({
            runCatching {
                val wav = WavIO.read(file)
                val fmt = AudioFormat(wav.sampleRate.toFloat(), 16, 1, true, false)
                val line: SourceDataLine = AudioSystem.getSourceDataLine(fmt)
                line.open(fmt); line.start(); _playing.value = true
                var i = (startMs * wav.sampleRate / 1000).toInt()
                val chunk = ByteArray(4096)
                while (!Thread.currentThread().isInterrupted && i < wav.samples.size) {
                    var k = 0
                    while (k < chunk.size && i < wav.samples.size) {
                        val v = (wav.samples[i++].coerceIn(-1f, 1f) * 32767).toInt()
                        chunk[k++] = v.toByte(); chunk[k++] = (v shr 8).toByte()
                    }
                    line.write(chunk, 0, k)
                }
                if (!Thread.currentThread().isInterrupted) line.drain()
                line.stop(); line.close()
            }
            _playing.value = false
        }, "music-preview")
        t.isDaemon = true; thread = t; t.start()
    }

    override fun stop() { thread?.interrupt(); thread = null; _playing.value = false }
    override fun release() = stop()
}
