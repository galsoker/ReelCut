package il.reelcut.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import il.reelcut.app.media.GrowableFloats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * Records the microphone at 48 kHz mono. Android's built-in (WebRTC-based on most devices) noise suppressor
 * is enabled when the phone offers it; the offline [Denoiser] runs afterwards for a cleaner result.
 */
class VoiceRecorder : il.reelcut.app.platform.VoiceRecorderService {
    companion object { const val SAMPLE_RATE = 48_000 }

    override val sampleRate = SAMPLE_RATE
    @Volatile override var level: Float = 0f
        private set
    @Volatile private var stopRequested = false

    override fun stop() { stopRequested = true }

    /** Blocks (in IO) until [stop] is called or the coroutine is cancelled. Returns the samples. */
    @SuppressLint("MissingPermission")
    override suspend fun record(): FloatArray = withContext(Dispatchers.IO) {
        stopRequested = false
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE / 5 * 2))
        val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
        // AGC pumps the background noise up between words, so keep it off.
        val agc = if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.apply { enabled = false } else null
        val out = GrowableFloats(SAMPLE_RATE * 30)
        val buf = ShortArray(SAMPLE_RATE / 50)
        try {
            rec.startRecording()
            while (coroutineContext.isActive && !stopRequested) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (k in 0 until n) { val f = buf[k] / 32768f; out.add(f); sum += f * f }
                level = sqrt(sum / n).toFloat()
            }
        } finally {
            runCatching { rec.stop() }
            ns?.release(); agc?.release()
            rec.release()
            level = 0f
        }
        out.toArray()
    }
}
