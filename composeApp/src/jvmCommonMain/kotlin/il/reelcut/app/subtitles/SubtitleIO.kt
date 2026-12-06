package il.reelcut.app.subtitles

import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionWord
import java.util.Locale

/**
 * Import/export of .srt and .vtt subtitles.
 * Times in the files are on the EDITED video's timeline (what the viewer sees); inside the project captions
 * live in source time, so we map both ways.
 *
 * Hebrew: many players put punctuation on the wrong side of right-to-left lines. Export can wrap Hebrew lines
 * with RLM marks (U+200F) so "שלום!" shows the "!" on the left, as it should.
 */
object SubtitleIO {

    private const val RLM = '‏'
    private val HEBREW = Regex("[\\u0590-\\u05FF]")

    data class Cue(val startMs: Long, val endMs: Long, val text: String, val words: List<CaptionWord> = emptyList())

    // ------------------------------------------------------------------ parsing

    fun parse(content: String): List<Cue> {
        val text = content.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        return if (text.trimStart().startsWith("WEBVTT")) parseVtt(text) else parseSrt(text)
    }

    private val timeLine = Regex("""((?:\d+:)?\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*((?:\d+:)?\d{1,2}:\d{2}[.,]\d{1,3})""")
    private val inlineTs = Regex("""<((?:\d+:)?\d{1,2}:\d{2}\.\d{1,3})>""")
    private val tags = Regex("""</?[a-zA-Z][^>]*>|\{\\[^}]*\}""")

    fun parseTime(s: String): Long {
        val parts = s.trim().replace(',', '.').split(':')
        val secParts = parts.last().split('.')
        val sec = secParts[0].toLong()
        val ms = secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0L
        val min = parts.getOrNull(parts.size - 2)?.toLong() ?: 0L
        val hr = if (parts.size >= 3) parts[parts.size - 3].toLong() else 0L
        return ((hr * 60 + min) * 60 + sec) * 1000 + ms
    }

    private fun parseSrt(text: String): List<Cue> = text.split(Regex("\n\\s*\n")).mapNotNull { block ->
        val lines = block.lines().filter { it.isNotBlank() }
        val ti = lines.indexOfFirst { timeLine.containsMatchIn(it) }
        if (ti < 0) return@mapNotNull null
        val m = timeLine.find(lines[ti])!!
        val body = lines.drop(ti + 1).joinToString(" ") { clean(it) }.trim()
        if (body.isEmpty()) null else Cue(parseTime(m.groupValues[1]), parseTime(m.groupValues[2]), body)
    }.sortedBy { it.startMs }

    private fun parseVtt(text: String): List<Cue> = text.split(Regex("\n\\s*\n")).mapNotNull { block ->
        val lines = block.lines().filter { it.isNotBlank() }
        if (lines.isEmpty() || lines[0].startsWith("WEBVTT") || lines[0].startsWith("NOTE") || lines[0].startsWith("STYLE") || lines[0].startsWith("REGION")) return@mapNotNull null
        val ti = lines.indexOfFirst { timeLine.containsMatchIn(it) }
        if (ti < 0) return@mapNotNull null
        val m = timeLine.find(lines[ti])!!
        val start = parseTime(m.groupValues[1])
        val end = parseTime(m.groupValues[2])
        val raw = lines.drop(ti + 1).joinToString(" ")
        val words = karaokeWords(raw, start, end)
        val body = clean(inlineTs.replace(raw, "")).trim()
        if (body.isEmpty()) null else Cue(start, end, body, words)
    }.sortedBy { it.startMs }

    /** VTT karaoke: "<00:01.200>word <00:01.600>next" gives each word its own start time. */
    private fun karaokeWords(raw: String, start: Long, end: Long): List<CaptionWord> {
        if (!inlineTs.containsMatchIn(raw)) return emptyList()
        val out = ArrayList<CaptionWord>()
        var t = start
        var last = 0
        val pieces = ArrayList<Pair<Long, String>>()
        for (m in inlineTs.findAll(raw)) {
            pieces.add(t to raw.substring(last, m.range.first))
            t = parseTime(m.groupValues[1]); last = m.range.last + 1
        }
        pieces.add(t to raw.substring(last))
        val flat = pieces.flatMap { (ts, s) -> clean(s).split(Regex("\\s+")).filter { it.isNotBlank() }.map { ts to it } }
        flat.forEachIndexed { i, (ts, w) ->
            val next = flat.getOrNull(i + 1)?.first ?: end
            out.add(CaptionWord(w, ts, maxOf(next, ts + 50)))
        }
        return out
    }

    private fun clean(s: String) = tags.replace(s, "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace(RLM.toString(), "").replace("‎", "").replace(Regex("\\s+"), " ").trim()

    /** Converts imported cues (edited timeline) into caption lines (source time). */
    fun toCaptionLines(cues: List<Cue>, mapper: TimeMapper): List<CaptionLine> = cues.map { c ->
        val s = mapper.outputToSource(c.startMs)
        val e = maxOf(mapper.outputToSource((c.endMs - 1).coerceAtLeast(c.startMs)) + 1, s + 200)
        val words = if (c.words.isNotEmpty()) c.words.map { CaptionWord(it.text, mapper.outputToSource(it.startMs), mapper.outputToSource(it.endMs)) }
        else spread(c.text, s, e)
        CaptionLine(startMs = s, endMs = e, text = c.text, words = words)
    }

    fun spread(text: String, start: Long, end: Long): List<CaptionWord> {
        val parts = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return emptyList()
        val total = parts.sumOf { it.length }.coerceAtLeast(1)
        var t = start.toDouble()
        val span = (end - start).toDouble()
        return parts.map { w -> val d = span * w.length / total; CaptionWord(w, t.toLong(), (t + d).toLong()).also { t += d } }
    }

    // ------------------------------------------------------------------ writing

    private fun fmt(ms: Long, comma: Boolean): String {
        val h = ms / 3_600_000; val m = ms / 60_000 % 60; val s = ms / 1000 % 60; val x = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d%s%03d", h, m, s, if (comma) "," else ".", x)
    }

    private fun bidiSafe(text: String, enabled: Boolean) =
        if (enabled && HEBREW.containsMatchIn(text)) "$RLM$text$RLM" else text

    /** Captions in output time (a caption over a cut may become several cues). */
    fun cuesFor(captions: List<CaptionLine>, mapper: TimeMapper): List<Cue> =
        captions.flatMap { c ->
            mapper.sourceRangeToOutput(c.startMs, c.endMs).map { r ->
                val offset = r.first - maxOf(c.startMs, 0)
                val words = c.words.mapNotNull { w ->
                    val o = mapper.sourceRangeToOutput(w.startMs, w.endMs).firstOrNull { it.first >= r.first - 1 && it.last <= r.last + 1 }
                    o?.let { CaptionWord(w.text, it.first, it.last) }
                }
                Cue(r.first, r.last, c.text, words).also { if (offset < 0) Unit }
            }
        }.sortedBy { it.startMs }

    fun toSrt(cues: List<Cue>, bidiSafe: Boolean = true): String = buildString {
        cues.forEachIndexed { i, c ->
            append(i + 1).append('\n')
            append(fmt(c.startMs, true)).append(" --> ").append(fmt(c.endMs, true)).append('\n')
            append(bidiSafe(c.text, bidiSafe)).append("\n\n")
        }
    }

    fun toVtt(cues: List<Cue>, bidiSafe: Boolean = true, karaoke: Boolean = false): String = buildString {
        append("WEBVTT\n\n")
        for (c in cues) {
            append(fmt(c.startMs, false)).append(" --> ").append(fmt(c.endMs, false)).append('\n')
            val body = if (karaoke && c.words.size > 1) c.words.mapIndexed { i, w ->
                if (i == 0) w.text else "<${fmt(w.startMs, false)}>${w.text}"
            }.joinToString(" ") else c.text
            append(bidiSafe(body, bidiSafe)).append("\n\n")
        }
    }
}
