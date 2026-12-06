package il.reelcut.app.music

import il.reelcut.app.model.MusicCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Royalty-free background music, composed and synthesized by the app itself (drums, bass, pads, plucked
 * strings, piano). Every track is original and released under CC0 by the project, so it is safe for
 * UGC and Meta/TikTok ads: no attribution, no claims, no strikes, nothing downloaded.
 *
 * Rendering is deterministic: the same spec always produces the same audio, so a track can be re-created
 * on any device instead of being stored.
 */
object MusicSynth {
    const val SR = 48_000

    enum class Style { HOUSE, POP, MINIMAL, MINIMAL_PIANO, AMBIENT, ELEGANT, TRAP, FUTURE_BASS, STRUM, FINGERPICK }

    data class Spec(
        val id: String,
        val title: String,
        val category: MusicCategory,
        val style: Style,
        val bpm: Int,
        /** MIDI note of the key's root (e.g. 57 = A3). */
        val root: Int,
        val minor: Boolean,
        /** Chord per bar, as scale degrees 0..6. */
        val progression: List<Int>,
        val bars: Int = 16,
        val seed: Int = 1,
    ) {
        val durationMs: Long get() = (bars * 4 * 60_000L) / bpm
    }

    private val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    private val MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 10)

    private class Ctx(val spec: Spec, n: Int) {
        val drums = FloatArray(n)
        val bass = FloatArray(n)
        val harmony = FloatArray(n)
        val lead = FloatArray(n)
        val pump = FloatArray(n) { 1f }
        val rnd = Random(spec.seed)
        val beat = 60.0 / spec.bpm
        val bar = beat * 4
    }

    fun render(spec: Spec): FloatArray {
        val loopLen = (spec.bars * 4 * 60.0 / spec.bpm * SR).toInt()
        val tail = SR * 3
        val c = Ctx(spec, loopLen + tail)
        for (b in 0 until spec.bars) {
            val chord = chordNotes(spec, spec.progression[b % spec.progression.size])
            arrange(c, b, chord)
        }
        val n = loopLen + tail
        val delayed = FloatArray(n)
        addDelay(c.lead, delayed, (c.beat * 0.75 * SR).toInt(), 0.32f, 0.28f)
        addDelay(c.harmony, delayed, (c.beat * 0.5 * SR).toInt(), 0.2f, if (spec.style == Style.AMBIENT || spec.style == Style.ELEGANT) 0.3f else 0.12f)
        val mix = FloatArray(n)
        for (i in 0 until n) {
            mix[i] = c.drums[i] * 0.9f + c.bass[i] * 0.8f * c.pump[i] + c.harmony[i] * 0.55f * c.pump[i] + c.lead[i] * 0.5f + delayed[i]
        }
        // Seamless loop: the tail (decays, echoes) wraps around onto the beginning.
        val out = FloatArray(loopLen)
        for (i in 0 until loopLen) out[i] = mix[i]
        for (i in 0 until tail) out[i % loopLen] += mix[loopLen + i]
        // Normalize to -1 dBFS with gentle saturation.
        var peak = 1e-6f
        for (v in out) peak = max(peak, abs(v))
        val g = 0.89f / peak
        for (i in out.indices) out[i] = tanh((out[i] * g * 1.1f).toDouble()).toFloat() * 0.92f
        return out
    }

    // ------------------------------------------------------------------ arrangement per style

    private fun arrange(c: Ctx, barIndex: Int, chord: IntArray) {
        val s = c.spec
        val t0 = barIndex * c.bar
        val q = c.beat
        val rootHz = hz(chord[0] - 12)
        val section = barIndex / 4 // 0..3: build-up over the loop
        when (s.style) {
            Style.HOUSE -> {
                for (k in 0 until 4) { kick(c, t0 + k * q, 1f); sidechain(c, t0 + k * q, q) }
                clap(c, t0 + q, 0.7f); clap(c, t0 + 3 * q, 0.7f)
                for (k in 0 until 4) hat(c, t0 + k * q + q / 2, 0.35f, open = true)
                if (section >= 1) for (k in 0 until 16) hat(c, t0 + k * q / 4, if (k % 2 == 0) 0.12f else 0.2f, false)
                for (k in 0 until 4) bassNote(c, t0 + k * q + q / 2, q * 0.45, rootHz, 0.8f)
                pad(c, t0, c.bar, chord.map { hz(it) }, 0.35f)
                if (section >= 2) for (k in 0 until 16) if (k % 3 != 2) pluck(c.lead, t0 + k * q / 4, hz(chord[k % 3] + 12), 0.3, 0.35f)
            }
            Style.POP -> {
                kick(c, t0, 1f); kick(c, t0 + 1.5 * q, 0.8f); kick(c, t0 + 2 * q, 1f)
                snare(c, t0 + q, 0.8f); snare(c, t0 + 3 * q, 0.8f)
                for (k in 0 until 8) hat(c, t0 + k * q / 2, if (k % 2 == 0) 0.25f else 0.15f, false)
                for (k in 0 until 8) bassNote(c, t0 + k * q / 2, q * 0.4, rootHz, 0.7f)
                for (k in 0 until 4) supersaw(c.harmony, t0 + k * q + q / 2, q * 0.35, chord.map { hz(it) }, 0.25f)
                if (section % 2 == 1) melody(c, t0, chord, 8, 0.4f)
            }
            Style.MINIMAL -> {
                kick(c, t0, 0.7f); kick(c, t0 + 2.5 * q, 0.6f)
                rim(c, t0 + q, 0.4f); rim(c, t0 + 3 * q, 0.4f)
                for (k in 0 until 16) shaker(c, t0 + k * q / 4, if (k % 4 == 2) 0.22f else 0.1f)
                subBass(c, t0, c.bar * 0.95, rootHz, 0.7f)
                if (section >= 1) for (k in intArrayOf(0, 3, 6, 10, 13)) pluck(c.lead, t0 + k * q / 4, hz(chord[k % 3] + 12), 0.5, 0.35f)
                pad(c, t0, c.bar, chord.map { hz(it) }, 0.18f)
            }
            Style.MINIMAL_PIANO -> {
                kick(c, t0, 0.6f); kick(c, t0 + 2 * q, 0.5f)
                clap(c, t0 + q, 0.35f); clap(c, t0 + 3 * q, 0.35f)
                for (k in 0 until 8) shaker(c, t0 + k * q / 2, 0.1f)
                for (k in intArrayOf(0, 3, 6)) chord.forEach { piano(c.harmony, t0 + k * q / 2, hz(it), q * 1.2, 0.3f) }
                subBass(c, t0, c.bar * 0.9, rootHz, 0.55f)
            }
            Style.AMBIENT -> {
                pad(c, t0, c.bar * 1.05, chord.map { hz(it) } + hz(chord[0] + 12), 0.45f)
                for (k in 0 until 8) piano(c.lead, t0 + k * q / 2, hz(chord[(k * 2) % 3] + 12), q * 1.5, 0.22f + 0.05f * c.rnd.nextFloat())
                subBass(c, t0, c.bar, rootHz, 0.35f)
            }
            Style.ELEGANT -> {
                pad(c, t0, c.bar * 1.05, chord.map { hz(it) }, 0.3f)
                piano(c.harmony, t0, hz(chord[0] - 12), c.bar, 0.35f)
                chord.forEachIndexed { i, n -> piano(c.harmony, t0 + q + i * 0.08, hz(n), q * 2, 0.25f) }
                chord.forEachIndexed { i, n -> piano(c.harmony, t0 + 2.5 * q + i * 0.08, hz(n), q * 1.5, 0.2f) }
                for (k in 0 until 8) shaker(c, t0 + k * q / 2, 0.06f)
                if (section >= 1) melody(c, t0, chord, 4, 0.3f, pianoLead = true)
            }
            Style.TRAP -> {
                kick(c, t0, 1f); kick(c, t0 + 1.75 * q, 0.7f); if (barIndex % 2 == 1) kick(c, t0 + 3.5 * q, 0.6f)
                snare(c, t0 + 2 * q, 1f)
                for (k in 0 until 16) {
                    val roll = section >= 2 && k >= 12 && barIndex % 2 == 1
                    if (roll) { hat(c, t0 + k * q / 4, 0.2f, false); hat(c, t0 + k * q / 4 + q / 12, 0.15f, false); hat(c, t0 + k * q / 4 + q / 6, 0.15f, false) }
                    else hat(c, t0 + k * q / 4, if (k % 2 == 0) 0.25f else 0.14f, false)
                }
                bass808(c, t0, q * 1.7, rootHz, 0.9f)
                bass808(c, t0 + 1.75 * q, q * 2.2, rootHz * if (barIndex % 2 == 1) 1.189f else 1f, 0.8f)
                if (section >= 1) supersaw(c.harmony, t0, c.bar * 0.9, chord.map { hz(it) }, 0.16f)
            }
            Style.FUTURE_BASS -> {
                kick(c, t0, 1f); kick(c, t0 + 2 * q, 1f)
                snare(c, t0 + q, 1f); clap(c, t0 + q, 0.6f); snare(c, t0 + 3 * q, 1f); clap(c, t0 + 3 * q, 0.6f)
                for (k in 0 until 4) sidechain(c, t0 + k * q, q)
                for (k in 0 until 8) hat(c, t0 + k * q / 2, 0.18f, k % 2 == 1)
                for (k in intArrayOf(0, 3, 6, 8, 11, 14)) supersaw(c.harmony, t0 + k * q / 4, q * 0.6, chord.map { hz(it) } + hz(chord[0] + 12), 0.28f)
                bassNote(c, t0, c.bar * 0.95, rootHz, 0.6f)
                if (section >= 2) melody(c, t0, chord, 8, 0.35f)
            }
            Style.STRUM -> {
                kick(c, t0, 0.55f); kick(c, t0 + 2 * q, 0.5f)
                for (k in 0 until 8) shaker(c, t0 + k * q / 2, if (k % 2 == 1) 0.16f else 0.08f)
                // Down, down-up, up-down-up strum pattern.
                val strums = listOf(0.0 to true, 1.0 to true, 1.5 to false, 2.5 to false, 3.0 to true, 3.5 to false)
                for ((pos, down) in strums) strum(c, t0 + pos * q, guitarVoicing(chord), down, q * 1.4)
                subBass(c, t0, c.bar * 0.9, rootHz, 0.4f)
            }
            Style.FINGERPICK -> {
                val v = guitarVoicing(chord)
                val order = intArrayOf(0, 3, 2, 4, 1, 3, 2, 4)
                for (k in 0 until 8) pluck(c.harmony, t0 + k * q / 2, v[order[k] % v.size], q * 2, 0.5f, damping = 0.996)
                kick(c, t0, 0.4f); for (k in 0 until 4) shaker(c, t0 + k * q + q / 2, 0.08f)
                subBass(c, t0, c.bar * 0.9, rootHz, 0.4f)
                if (section >= 2) melody(c, t0, chord, 4, 0.25f, pianoLead = true)
            }
        }
    }

    private fun melody(c: Ctx, t0: Double, chord: IntArray, notes: Int, amp: Float, pianoLead: Boolean = false) {
        val step = c.bar / notes
        val scale = if (c.spec.minor) MINOR else MAJOR
        for (k in 0 until notes) {
            if (c.rnd.nextFloat() < 0.2f) continue
            val note = if (k % 2 == 0) chord[c.rnd.nextInt(3)] + 12 else c.spec.root + 12 + scale[c.rnd.nextInt(7)]
            if (pianoLead) piano(c.lead, t0 + k * step, hz(note), step * 1.5, amp) else pluck(c.lead, t0 + k * step, hz(note), step * 1.2, amp)
        }
    }

    // ------------------------------------------------------------------ harmony

    private fun chordNotes(s: Spec, degree: Int): IntArray {
        val scale = if (s.minor) MINOR else MAJOR
        fun note(d: Int) = s.root + scale[d % 7] + 12 * (d / 7)
        return intArrayOf(note(degree), note(degree + 2), note(degree + 4))
    }

    private fun guitarVoicing(chord: IntArray): List<Double> =
        listOf(chord[0] - 12, chord[1] - 12, chord[2] - 12, chord[0], chord[1], chord[2]).map { hz(it) }

    private fun hz(midi: Int) = 440.0 * 2.0.pow((midi - 69) / 12.0)

    // ------------------------------------------------------------------ instruments

    private inline fun render(buf: FloatArray, t: Double, durS: Double, f: (x: Double, i: Int) -> Double) {
        val start = (t * SR).toInt()
        val len = (durS * SR).toInt()
        for (i in 0 until len) {
            val k = start + i
            if (k >= buf.size) break
            if (k >= 0) buf[k] += f(i.toDouble() / SR, i).toFloat()
        }
    }

    private fun kick(c: Ctx, t: Double, amp: Float) {
        var phase = 0.0
        render(c.drums, t, 0.45) { x, _ ->
            val f = 45 + 95 * exp(-x / 0.03)
            phase += 2 * PI * f / SR
            (sin(phase) * exp(-x / 0.16) + 0.3 * exp(-x / 0.003)) * amp
        }
    }

    private fun noise(c: Ctx) = c.rnd.nextDouble() * 2 - 1

    private fun snare(c: Ctx, t: Double, amp: Float) {
        var prev = 0.0
        render(c.drums, t, 0.3) { x, _ ->
            val n = noise(c); val hp = n - prev; prev = n
            (hp * 0.5 * exp(-x / 0.07) + sin(2 * PI * 190 * x) * 0.5 * exp(-x / 0.04)) * amp
        }
    }

    private fun rim(c: Ctx, t: Double, amp: Float) =
        render(c.drums, t, 0.06) { x, _ -> (sin(2 * PI * 820 * x) * 0.6 + noise(c) * 0.3) * exp(-x / 0.012) * amp }

    private fun clap(c: Ctx, t: Double, amp: Float) {
        for (b in 0 until 3) {
            var prev = 0.0
            render(c.drums, t + b * 0.011, if (b == 2) 0.22 else 0.02) { x, _ ->
                val n = noise(c); val hp = n - prev; prev = n
                hp * 0.45 * exp(-x / (if (b == 2) 0.06 else 0.006)) * amp
            }
        }
    }

    private fun hat(c: Ctx, t: Double, amp: Float, open: Boolean) {
        var p1 = 0.0; var p2 = 0.0
        render(c.drums, t, if (open) 0.25 else 0.06) { x, _ ->
            val n = noise(c); val h1 = n - p1; p1 = n; val h2 = h1 - p2; p2 = h1
            h2 * 0.25 * exp(-x / (if (open) 0.07 else 0.015)) * amp
        }
    }

    private fun shaker(c: Ctx, t: Double, amp: Float) {
        var p = 0.0
        render(c.drums, t, 0.1) { x, _ ->
            val n = noise(c); val h = n - p; p = n
            val env = min(1.0, x / 0.012) * exp(-x / 0.035)
            h * 0.35 * env * amp
        }
    }

    private fun sidechain(c: Ctx, t: Double, beat: Double) {
        val start = (t * SR).toInt()
        val len = (beat * SR).toInt()
        for (i in 0 until len) {
            val k = start + i
            if (k !in c.pump.indices) break
            val x = i.toDouble() / len
            c.pump[k] = min(c.pump[k], (0.35 + 0.65 * min(1.0, x / 0.55)).toFloat())
        }
    }

    private fun bassNote(c: Ctx, t: Double, dur: Double, f: Double, amp: Float) {
        var lp = 0.0
        render(c.bass, t, dur + 0.05) { x, _ ->
            val saw = 2 * ((x * f) % 1.0) - 1
            lp += (saw - lp) * 0.08
            val env = min(1.0, x / 0.005) * if (x > dur) exp(-(x - dur) / 0.015) else 1.0
            (lp * 0.6 + sin(2 * PI * f * x) * 0.6) * env * amp
        }
    }

    private fun subBass(c: Ctx, t: Double, dur: Double, f: Double, amp: Float) =
        render(c.bass, t, dur + 0.1) { x, _ ->
            val env = min(1.0, x / 0.03) * if (x > dur) exp(-(x - dur) / 0.04) else 1.0
            (sin(2 * PI * f * x) + 0.15 * sin(4 * PI * f * x)) * env * amp * 0.8
        }

    private fun bass808(c: Ctx, t: Double, dur: Double, f: Double, amp: Float) {
        var phase = 0.0
        render(c.bass, t, dur + 0.05) { x, _ ->
            val ff = f * (1 + 0.6 * exp(-x / 0.02))
            phase += 2 * PI * ff / SR
            val env = exp(-x / (dur * 0.7)) * if (x > dur) exp(-(x - dur) / 0.02) else 1.0
            tanh(sin(phase) * 1.8) * env * amp
        }
    }

    private fun pad(c: Ctx, t: Double, dur: Double, freqs: List<Double>, amp: Float) {
        for (f in freqs) for (d in doubleArrayOf(-0.006, 0.0, 0.007)) {
            var lp = 0.0
            val ff = f * (1 + d)
            val ph = c.rnd.nextDouble()
            render(c.harmony, t, dur + 0.6) { x, _ ->
                val saw = 2 * ((x * ff + ph) % 1.0) - 1
                lp += (saw - lp) * 0.035
                val env = min(1.0, x / 0.35) * if (x > dur) exp(-(x - dur) / 0.25) else 1.0
                lp * env * amp / (freqs.size * 1.5)
            }
        }
    }

    private fun supersaw(buf: FloatArray, t: Double, dur: Double, freqs: List<Double>, amp: Float) {
        for (f in freqs) for (d in doubleArrayOf(-0.012, -0.005, 0.0, 0.005, 0.012)) {
            var lp = 0.0
            val ff = f * (1 + d)
            render(buf, t, dur + 0.15) { x, _ ->
                val saw = 2 * ((x * ff + d * 31) % 1.0) - 1
                lp += (saw - lp) * 0.12
                val env = min(1.0, x / 0.01) * if (x > dur) exp(-(x - dur) / 0.06) else exp(-x / (dur * 2))
                lp * env * amp / (freqs.size * 2.2)
            }
        }
    }

    /** Karplus-Strong plucked string: sounds like an acoustic guitar or a pluck synth. */
    private fun pluck(buf: FloatArray, t: Double, f: Double, dur: Double, amp: Float, damping: Double = 0.994, rnd: Random = Random((f * 1000).toInt())) {
        val period = max(2, (SR / f).toInt())
        val line = DoubleArray(period) { rnd.nextDouble() * 2 - 1 }
        var idx = 0
        render(buf, t, dur + 0.3) { x, _ ->
            val next = (idx + 1) % period
            val v = line[idx]
            line[idx] = (line[idx] + line[next]) * 0.5 * damping
            idx = next
            val env = if (x > dur) exp(-(x - dur) / 0.08) else 1.0
            v * env * amp * 0.6
        }
    }

    private fun strum(c: Ctx, t: Double, strings: List<Double>, down: Boolean, dur: Double) {
        val order = if (down) strings else strings.reversed()
        order.forEachIndexed { i, f -> pluck(c.harmony, t + i * 0.012, f, dur, if (down) 0.32f else 0.22f, damping = 0.997) }
    }

    private fun piano(buf: FloatArray, t: Double, f: Double, dur: Double, amp: Float) =
        render(buf, t, dur + 0.4) { x, _ ->
            var s = 0.0
            for (h in 1..6) {
                val fh = f * h * (1 + 0.0004 * h * h)
                s += sin(2 * PI * fh * x) / h.toDouble().pow(1.4) * exp(-x * (1.2 + h * 0.9))
            }
            val env = min(1.0, x / 0.004) * if (x > dur) exp(-(x - dur) / 0.12) else 1.0
            s * env * amp * 0.5
        }

    private fun addDelay(src: FloatArray, dst: FloatArray, delay: Int, feedback: Float, mix: Float) {
        if (delay <= 0) return
        val line = FloatArray(src.size)
        for (i in src.indices) {
            val d = if (i >= delay) line[i - delay] else 0f
            line[i] = src[i] + d * feedback
            dst[i] += d * mix
        }
    }
}
