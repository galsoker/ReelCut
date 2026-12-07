package il.reelcut.app.engine

import il.reelcut.app.model.Project
import java.util.UUID

/** What is selected on the multi-track timeline. */
enum class TrackKind { VIDEO, TEXT, VOICE, MUSIC, CAPTION }
data class TimelineSel(val kind: TrackKind, val id: String)

private const val MIN_MS = 200L

/** Start/end (output time) of the selected item, for the action bar and the handles. */
fun Project.rangeOf(sel: TimelineSel): LongRange? = when (sel.kind) {
    TrackKind.VIDEO -> {
        val m = TimeMapper(segments); val i = segments.indexOfFirst { it.id == sel.id }
        if (i < 0) null else m.segmentOutputStarts[i]..(m.segmentOutputStarts[i] + segments[i].durationMs)
    }
    TrackKind.TEXT -> textLayers.firstOrNull { it.id == sel.id }?.let { it.startMs..it.endMs }
    TrackKind.VOICE -> voiceClips.firstOrNull { it.id == sel.id }?.let { it.offsetMs..(it.offsetMs + it.durationMs) }
    TrackKind.MUSIC -> allMusic.firstOrNull { it.id == sel.id }?.let { it.offsetMs..(it.offsetMs + musicLength(it)) }
    TrackKind.CAPTION -> captions.firstOrNull { it.id == sel.id }?.let { c ->
        TimeMapper(segments).sourceRangeToOutput(c.startMs, c.endMs).let { r -> if (r.isEmpty()) null else r.first().first..r.last().last }
    }
}

/** Length of a music clip on the timeline. */
fun Project.musicLength(m: il.reelcut.app.model.MusicTrack): Long {
    val trimmed = ((m.endInTrackMs ?: m.trackDurationMs) - m.startInTrackMs).coerceAtLeast(MIN_MS)
    return (m.lengthMs ?: if (m.loop) outputDurationMs - m.offsetMs else trimmed).coerceIn(MIN_MS, (outputDurationMs - m.offsetMs).coerceAtLeast(MIN_MS))
}

private fun Project.updateMusic(id: String, t: (il.reelcut.app.model.MusicTrack) -> il.reelcut.app.model.MusicTrack): Project =
    if (music?.id == id) copy(music = t(music)) else copy(extraMusic = extraMusic.map { if (it.id == id) t(it) else it })

/** Drag the whole item by [deltaMs] (live while dragging: no undo step per frame). */
fun EditorController.moveItem(sel: TimelineSel, deltaMs: Long) = update(recordUndo = false) { p ->
    val dur = p.outputDurationMs
    when (sel.kind) {
        TrackKind.TEXT -> p.copy(textLayers = p.textLayers.map { l ->
            if (l.id != sel.id) l else { val len = l.endMs - l.startMs; val s = (l.startMs + deltaMs).coerceIn(0, (dur - len).coerceAtLeast(0)); l.copy(startMs = s, endMs = s + len) }
        })
        TrackKind.VOICE -> p.copy(voiceClips = p.voiceClips.map { v -> if (v.id != sel.id) v else v.copy(offsetMs = (v.offsetMs + deltaMs).coerceIn(0, (dur - MIN_MS).coerceAtLeast(0))) })
        TrackKind.MUSIC -> p.updateMusic(sel.id) { m ->
            val len = p.musicLength(m)
            m.copy(offsetMs = (m.offsetMs + deltaMs).coerceIn(0, (dur - MIN_MS).coerceAtLeast(0)), lengthMs = m.lengthMs ?: len)
        }
        TrackKind.CAPTION -> p.copy(captions = p.captions.map { c ->
            if (c.id != sel.id) c else {
                val d = deltaMs.coerceAtLeast(-c.startMs)
                c.copy(startMs = c.startMs + d, endMs = c.endMs + d, words = c.words.map { it.copy(startMs = it.startMs + d, endMs = it.endMs + d) })
            }
        }.sortedBy { it.startMs })
        TrackKind.VIDEO -> p
    }
}

/** Drag the start (or end) edge by [deltaMs]: trims audio/video inside, shortens/lengthens text and captions. */
fun EditorController.trimItem(sel: TimelineSel, startEdge: Boolean, deltaMs: Long) = update(recordUndo = false) { p ->
    val dur = p.outputDurationMs
    when (sel.kind) {
        TrackKind.VIDEO -> {
            val i = p.segments.indexOfFirst { it.id == sel.id }
            if (i < 0) p else {
                val s = p.segments[i]
                val ns = if (startEdge) s.copy(sourceStartMs = (s.sourceStartMs + deltaMs).coerceIn(0, s.sourceEndMs - 300))
                else s.copy(sourceEndMs = (s.sourceEndMs + deltaMs).coerceIn(s.sourceStartMs + 300, p.sourceDurationMs))
                p.copy(segments = p.segments.toMutableList().apply { set(i, ns) })
            }
        }
        TrackKind.TEXT -> p.copy(textLayers = p.textLayers.map { l ->
            if (l.id != sel.id) l
            else if (startEdge) l.copy(startMs = (l.startMs + deltaMs).coerceIn(0, l.endMs - MIN_MS))
            else l.copy(endMs = (l.endMs + deltaMs).coerceIn(l.startMs + MIN_MS, dur))
        })
        TrackKind.VOICE -> p.copy(voiceClips = p.voiceClips.map { v ->
            if (v.id != sel.id) v
            else if (startEdge) {
                val d = deltaMs.coerceIn(-v.trimStartMs, v.durationMs - MIN_MS)
                v.copy(offsetMs = (v.offsetMs + d).coerceAtLeast(0), trimStartMs = v.trimStartMs + d, durationMs = v.durationMs - d)
            } else v.copy(durationMs = (v.durationMs + deltaMs).coerceAtLeast(MIN_MS))
        })
        TrackKind.MUSIC -> p.updateMusic(sel.id) { m ->
            val len = p.musicLength(m)
            if (startEdge) {
                val d = deltaMs.coerceIn(-m.offsetMs, len - MIN_MS)
                val track = m.trackDurationMs.coerceAtLeast(1)
                m.copy(offsetMs = m.offsetMs + d, lengthMs = len - d, startInTrackMs = ((m.startInTrackMs + d) % track + track) % track)
            } else m.copy(lengthMs = (len + deltaMs).coerceIn(MIN_MS, (dur - m.offsetMs).coerceAtLeast(MIN_MS)))
        }
        TrackKind.CAPTION -> p.copy(captions = p.captions.map { c ->
            if (c.id != sel.id) c
            else if (startEdge) c.copy(startMs = (c.startMs + deltaMs).coerceIn(0, c.endMs - MIN_MS))
            else c.copy(endMs = (c.endMs + deltaMs).coerceAtLeast(c.startMs + MIN_MS))
        })
    }
}

/** Splits the selected item at the playhead into two independent pieces. */
fun EditorController.splitSelected() {
    val sel = timelineSel.value ?: return
    val p = project.value ?: return
    val t = position.value
    val r = p.rangeOf(sel) ?: return
    if (t - r.first < MIN_MS || r.last - t < MIN_MS) { say("הסמן צריך להיות בתוך הפריט"); return }
    when (sel.kind) {
        TrackKind.VIDEO -> { splitAtPlayhead(); return }
        TrackKind.TEXT -> update { pr ->
            val l = pr.textLayers.first { it.id == sel.id }
            pr.copy(textLayers = pr.textLayers.flatMap { if (it.id == sel.id) listOf(l.copy(endMs = t), l.copy(id = UUID.randomUUID().toString(), startMs = t)) else listOf(it) })
        }
        TrackKind.VOICE -> update { pr ->
            pr.copy(voiceClips = pr.voiceClips.flatMap { v ->
                if (v.id != sel.id) listOf(v) else {
                    val cut = t - v.offsetMs
                    listOf(v.copy(durationMs = cut), v.copy(id = UUID.randomUUID().toString(), offsetMs = t, trimStartMs = v.trimStartMs + cut, durationMs = v.durationMs - cut))
                }
            })
        }
        TrackKind.MUSIC -> update { pr ->
            val m = pr.allMusic.first { it.id == sel.id }
            val len = pr.musicLength(m); val cut = t - m.offsetMs
            val track = m.trackDurationMs.coerceAtLeast(1)
            val second = m.copy(id = UUID.randomUUID().toString(), offsetMs = t, lengthMs = len - cut, loop = true,
                startInTrackMs = (m.startInTrackMs + cut % track) % track)
            pr.updateMusic(sel.id) { it.copy(lengthMs = cut) }.let { it.copy(extraMusic = it.extraMusic + second) }
        }
        TrackKind.CAPTION -> {
            val c = p.captions.first { it.id == sel.id }
            val src = sourcePosition(t)
            val at = c.words.indexOfFirst { it.startMs >= src }.takeIf { it > 0 }
            splitCaption(sel.id, at)
        }
    }
    say("פוצל במיקום הסמן")
}

fun EditorController.deleteSelected() {
    val sel = timelineSel.value ?: return
    when (sel.kind) {
        TrackKind.VIDEO -> project.value?.segments?.indexOfFirst { it.id == sel.id }?.takeIf { it >= 0 }?.let { deleteSegment(it) }
        TrackKind.TEXT -> deleteLayer(sel.id)
        TrackKind.VOICE -> deleteVoiceClip(sel.id)
        TrackKind.MUSIC -> if (project.value?.music?.id == sel.id) removeMusic() else update { p -> p.copy(extraMusic = p.extraMusic.filterNot { it.id == sel.id }) }
        TrackKind.CAPTION -> deleteCaption(sel.id)
    }
    timelineSel.value = null
}

/** Copy right after the original (video: the clip is repeated). */
fun EditorController.duplicateSelected() {
    val sel = timelineSel.value ?: return
    val p = project.value ?: return
    val r = p.rangeOf(sel) ?: return
    val len = r.last - r.first
    val newId = UUID.randomUUID().toString()
    when (sel.kind) {
        TrackKind.VIDEO -> update { pr ->
            val i = pr.segments.indexOfFirst { it.id == sel.id }
            pr.copy(segments = pr.segments.toMutableList().apply { add(i + 1, pr.segments[i].copy(id = newId)) })
        }
        TrackKind.TEXT -> update { pr -> val l = pr.textLayers.first { it.id == sel.id }; pr.copy(textLayers = pr.textLayers + l.copy(id = newId, startMs = l.endMs, endMs = (l.endMs + len).coerceAtMost(pr.outputDurationMs))) }
        TrackKind.VOICE -> update { pr -> val v = pr.voiceClips.first { it.id == sel.id }; pr.copy(voiceClips = pr.voiceClips + v.copy(id = newId, offsetMs = v.offsetMs + v.durationMs)) }
        TrackKind.MUSIC -> update { pr -> val m = pr.allMusic.first { it.id == sel.id }; pr.copy(extraMusic = pr.extraMusic + m.copy(id = newId, offsetMs = r.last, lengthMs = len)) }
        TrackKind.CAPTION -> { say("לכתוביות אין שכפול. אפשר להוסיף כתובית חדשה בסמן."); return }
    }
    timelineSel.value = TimelineSel(sel.kind, newId)
}

/** Video only: move the selected clip one place earlier/later. */
fun EditorController.moveClip(dir: Int) = update { p ->
    val sel = timelineSel.value ?: return@update p
    val i = p.segments.indexOfFirst { it.id == sel.id }
    val j = i + dir
    if (i < 0 || j !in p.segments.indices) p
    else p.copy(segments = p.segments.toMutableList().apply { val x = removeAt(i); add(j, x) })
}

/** Moves the selected item so it starts at the playhead. */
fun EditorController.selectedToPlayhead() {
    val sel = timelineSel.value ?: return
    val r = project.value?.rangeOf(sel) ?: return
    checkpoint(); moveItem(sel, position.value - r.first)
}

/** Volume of the selected voice/music clip (0..2 for voice, 0..1 for music). */
fun EditorController.setSelectedVolume(v: Float) {
    val sel = timelineSel.value ?: return
    update(recordUndo = false) { p ->
        when (sel.kind) {
            TrackKind.VOICE -> p.copy(voiceClips = p.voiceClips.map { if (it.id == sel.id) it.copy(gain = v) else it })
            TrackKind.MUSIC -> p.updateMusic(sel.id) { it.copy(volume = v) }
            else -> p
        }
    }
}

/** The segment the user taps also becomes the "selected clip" for the old controls. */
fun EditorController.select(sel: TimelineSel?) {
    timelineSel.value = sel
    val p = project.value ?: return
    when (sel?.kind) {
        TrackKind.VIDEO -> selectedSegment.value = p.segments.indexOfFirst { it.id == sel.id }.coerceAtLeast(0)
        TrackKind.TEXT -> selectedLayerId.value = sel.id
        else -> {}
    }
}

