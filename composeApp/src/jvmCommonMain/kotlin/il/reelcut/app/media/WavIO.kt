package il.reelcut.app.media

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal 16-bit PCM mono WAV reader/writer. */
object WavIO {

    fun write(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        val dataBytes = samples.size * 2
        BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + dataBytes); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(sampleRate); h.putInt(sampleRate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(dataBytes)
            out.write(h.array())
            val chunk = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                if (chunk.remaining() < 2) { out.write(chunk.array(), 0, chunk.position()); chunk.clear() }
                chunk.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            out.write(chunk.array(), 0, chunk.position())
        }
    }

    data class Wav(val samples: FloatArray, val sampleRate: Int)

    /** Reads a 16-bit PCM WAV written by [write] (or any standard mono/stereo 16-bit WAV). */
    fun read(file: File): Wav {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt())
            raf.readFully(bytes)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var sampleRate = 48000
            var channels = 1
            var dataStart = 44
            var dataLen = bytes.size - 44
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4)
                val len = bb.getInt(pos + 4)
                if (id == "fmt ") {
                    channels = bb.getShort(pos + 10).toInt()
                    sampleRate = bb.getInt(pos + 12)
                } else if (id == "data") {
                    dataStart = pos + 8
                    dataLen = minOf(len, bytes.size - dataStart)
                    break
                }
                pos += 8 + len + (len and 1)
            }
            val frames = dataLen / 2 / channels
            val out = FloatArray(frames)
            var p = dataStart
            for (f in 0 until frames) {
                var s = 0f
                for (c in 0 until channels) { s += bb.getShort(p) / 32768f; p += 2 }
                out[f] = s / channels
            }
            return Wav(out, sampleRate)
        }
    }
}
