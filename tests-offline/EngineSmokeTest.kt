import il.reelcut.app.audio.SilenceRemover
import il.reelcut.app.music.*
import il.reelcut.app.subtitles.SubtitleIO
import il.reelcut.app.drafts.DraftJanitor
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.model.*
import il.reelcut.app.media.WavIO
import kotlin.math.*

fun main() {
    // --- silence remover: 3 "words" (voiced 150Hz harmonic tone) separated by 1.0s silences with light noise, plus a breath (noise burst)
    val sr = 48000; val rnd = java.util.Random(3)
    fun tone(ms: Int) = FloatArray(sr*ms/1000) { i -> (0.3*sin(2*PI*150*i/sr) + 0.15*sin(2*PI*300*i/sr) + 0.08*sin(2*PI*450*i/sr)).toFloat() }
    fun sil(ms: Int, amp: Double = 0.002) = FloatArray(sr*ms/1000) { (rnd.nextGaussian()*amp).toFloat() }
    fun breath(ms: Int) = FloatArray(sr*ms/1000) { i -> (rnd.nextGaussian()*0.03*sin(PI*i/(sr*ms/1000.0))).toFloat() }
    val parts = listOf(sil(300), tone(700), sil(1000), tone(500), sil(250), tone(600), sil(400), breath(350), sil(500), tone(800), sil(600))
    val input = parts.reduce { a, b -> a + b }
    val r = SilenceRemover.process(input, sr)
    println("silence: in=${r.inputMs}ms out=${r.outputMs}ms removed=${r.removedMs}ms kept=${r.keptRanges.size} ranges ${r.keptRanges}")
    val r2 = SilenceRemover.process(input, sr, SilenceRemover.Settings(removeBreaths = false))
    println("no-breath-removal out=${r2.outputMs}ms")
    // expected speech total = 700+500+600+800 = 2600 + 250 kept short gap + paddings
    // --- music
    val dir = java.io.File("/tmp/t2/music"); dir.mkdirs()
    for (spec in MusicLibrary.tracks) {
        val t0 = System.nanoTime()
        val pcm = MusicSynth.render(spec)
        var peak = 0f; var s = 0.0; var nan = false
        for (v in pcm) { if (v.isNaN()) nan = true; peak = max(peak, abs(v)); s += v*v }
        val rms = 20*log10(sqrt(s/pcm.size))
        // first vs last 50ms continuity (loop seam)
        println("%-16s %3dbpm dur=%5.1fs peak=%.2f rms=%.1fdB nan=%b time=%dms".format(spec.id, spec.bpm, pcm.size/48000.0, peak, rms, nan, (System.nanoTime()-t0)/1000000))
        WavIO.write(java.io.File(dir, spec.id + ".wav"), pcm.copyOf(min(pcm.size, 48000*14)), 48000)
    }
    // --- subtitles
    val srt = "﻿1\r\n00:00:01,000 --> 00:00:02,500\r\nשלום <i>לכולם</i>!\r\n\r\n2\r\n00:00:03,200 --> 00:00:05,000\r\nשורה שנייה\r\nעם המשך\r\n"
    val cues = SubtitleIO.parse(srt)
    println("srt: $cues")
    val vtt = "WEBVTT\n\nNOTE comment\n\nid1\n00:01.000 --> 00:03.000 align:center\nהיום <00:01.600>אני <00:02.200>מראה\n"
    val vc = SubtitleIO.parse(vtt); println("vtt: ${vc[0].text} words=${vc[0].words}")
    val m = TimeMapper(listOf(Segment(sourceStartMs = 0, sourceEndMs = 2000), Segment(sourceStartMs = 3000, sourceEndMs = 6000)))
    val lines = SubtitleIO.toCaptionLines(cues, m)
    println("toLines: " + lines.map { "${it.startMs}-${it.endMs} ${it.text}" })
    val back = SubtitleIO.toSrt(SubtitleIO.cuesFor(lines, m))
    println("re-export:\n" + back.replace("‏", "<RLM>"))
    println(SubtitleIO.toVtt(SubtitleIO.cuesFor(listOf(CaptionLine(startMs=0,endMs=1500,text="היום אני מראה",words=SubtitleIO.spread("היום אני מראה",0,1500))), m), karaoke = true))
    // --- janitor
    val now = 1_000_000_000_000L; val h = 3_600_000L
    val ds = listOf(DraftJanitor.DraftInfo("a", now-50*h, now-49*h, false, 10), DraftJanitor.DraftInfo("b", now-50*h, now-10*h, false, 10), DraftJanitor.DraftInfo("c", now-90*h, now-90*h, true, 10))
    println("delete(lastEdit)=" + DraftJanitor.toDelete(ds, now).map{it.id} + " delete(creation)=" + DraftJanitor.toDelete(ds, now, DraftJanitor.CountFrom.CREATION).map{it.id} + " labels=" + ds.map { DraftJanitor.label(DraftJanitor.remainingMs(it, now)) })
}
