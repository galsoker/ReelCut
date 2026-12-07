package il.reelcut.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Applies a time-varying gain to the original video audio during export:
 * user volume × automatic ducking (lowered while the voiceover speaks), with smooth ramps.
 *
 * @param itemOffsetMs output time at which this clip starts (the processor counts frames from the clip start).
 */
@OptIn(UnstableApi::class)
class GainAudioProcessor(
    private val itemOffsetMs: Long,
    private val gainAt: (outputMs: Long) -> Float,
    /** Per-sample multiplier by output time (ms): short fades at cuts so clips never meet with a click. */
    private val edgeAt: ((outputMs: Double) -> Float)? = null,
) : BaseAudioProcessor() {

    private var framesProcessed = 0L
    private var currentGain = -1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val fmt = inputAudioFormat
        val out = replaceOutputBuffer(remaining)
        inputBuffer.order(ByteOrder.nativeOrder())
        val isFloat = fmt.encoding == C.ENCODING_PCM_FLOAT
        val channels = fmt.channelCount
        val frames = remaining / fmt.bytesPerFrame
        val block = (fmt.sampleRate / 100).coerceAtLeast(1) // recompute target gain every 10 ms
        var target = 1f
        for (f in 0 until frames) {
            if (f % block == 0) {
                target = gainAt(itemOffsetMs + (framesProcessed + f) * 1000L / fmt.sampleRate)
                if (currentGain < 0) currentGain = target
            }
            // One-pole smoothing ≈ 15 ms, no clicks when the gain changes.
            currentGain += (target - currentGain) * 0.0015f
            val g = if (edgeAt == null) currentGain
                else currentGain * edgeAt.invoke(itemOffsetMs + (framesProcessed + f) * 1000.0 / fmt.sampleRate)
            for (c in 0 until channels) {
                if (isFloat) {
                    out.putFloat((inputBuffer.float * g).coerceIn(-1f, 1f))
                } else {
                    val v = (inputBuffer.short * g).toInt().coerceIn(-32768, 32767)
                    out.putShort(v.toShort())
                }
            }
        }
        framesProcessed += frames
        out.flip()
    }

    override fun onFlush() {
        framesProcessed = 0
        currentGain = -1f
    }
}
