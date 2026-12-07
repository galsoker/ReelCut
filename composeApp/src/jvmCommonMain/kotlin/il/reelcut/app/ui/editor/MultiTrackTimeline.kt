package il.reelcut.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.VerticalAlignCenter
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.EditorTab
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.engine.TimelineSel
import il.reelcut.app.engine.TrackKind
import il.reelcut.app.engine.deleteSelected
import il.reelcut.app.engine.duplicateSelected
import il.reelcut.app.engine.moveClip
import il.reelcut.app.engine.moveItem
import il.reelcut.app.engine.musicLength
import il.reelcut.app.engine.rangeOf
import il.reelcut.app.engine.select
import il.reelcut.app.engine.selectedToPlayhead
import il.reelcut.app.engine.setSelectedVolume
import il.reelcut.app.engine.splitSelected
import il.reelcut.app.engine.trimItem
import il.reelcut.app.model.Project
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Surface2
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

private val VideoColor = Color(0xFFCFD8DF)
private val TextColor = Color(0xFF111111)
private val VoiceColor = Color(0xFF16A34A)
private val MusicColor = Color(0xFF0284C7)
private val CaptionColor = Color(0xFF7DD3FC)

/** One bar on a track. */
private data class Item(val sel: TimelineSel, val start: Long, val end: Long, val label: String, val color: Color)

/** Puts overlapping items on separate rows ("layers"). */
private fun lanes(items: List<Item>): List<List<Item>> {
    val rows = ArrayList<MutableList<Item>>()
    for (it in items.sortedBy { it.start }) {
        val row = rows.firstOrNull { r -> r.last().end <= it.start } ?: mutableListOf<Item>().also { rows.add(it) }
        row.add(it)
    }
    return rows
}

/**
 * Multi-track timeline: video clips with thumbnails, then text, captions, voiceover and music layers.
 * The playhead stays in the middle and the tracks scroll under it (time runs left → right).
 * Tap a bar to select it; drag a selected bar to move it; drag its white handles to trim it.
 * Pinch (or the − / + buttons) zooms.
 */
@Composable
fun MultiTrackTimeline(c: EditorController, p: Project, position: Long, height: Dp = 188.dp) {
    val images by c.thumbs.collectAsState()
    val sel by c.timelineSel.collectAsState()
    val playing by c.playing.collectAsState()
    var dpPerSec by remember { mutableFloatStateOf(48f) }
    val density = LocalDensity.current
    val pxPerMs = with(density) { dpPerSec.dp.toPx() } / 1000f
    val scroll = rememberScrollState()
    val mapper = remember(p.segments) { TimeMapper(p.segments) }
    val total = p.outputDurationMs.coerceAtLeast(1)
    val curPxPerMs by rememberUpdatedState(pxPerMs)
    val curPlaying by rememberUpdatedState(playing)

    // Playhead → scroll (not while the user is scrolling).
    LaunchedEffect(position, pxPerMs) { if (!scroll.isScrollInProgress) scroll.scrollTo((position * pxPerMs).roundToInt()) }
    // User scroll → seek.
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.value to scroll.isScrollInProgress }.collectLatest { (v, active) ->
            if (active) { if (curPlaying) c.player.pause(); c.seekTo((v / curPxPerMs).toLong()) }
        }
    }

    val video = p.segments.mapIndexed { i, s -> Item(TimelineSel(TrackKind.VIDEO, s.id), mapper.segmentOutputStarts[i], mapper.segmentOutputStarts[i] + s.durationMs, "", VideoColor) }
    val text = lanes(p.textLayers.map { Item(TimelineSel(TrackKind.TEXT, it.id), it.startMs, it.endMs, it.text.replace('\n', ' '), TextColor) })
    val caps = p.captions.mapNotNull { cl ->
        val r = mapper.sourceRangeToOutput(cl.startMs, cl.endMs)
        if (r.isEmpty()) null else Item(TimelineSel(TrackKind.CAPTION, cl.id), r.first().first, r.last().last, cl.text, CaptionColor)
    }
    val voice = lanes(p.voiceClips.map { Item(TimelineSel(TrackKind.VOICE, it.id), it.offsetMs, it.offsetMs + it.durationMs, it.label.ifBlank { "הקלטה" }, VoiceColor) })
    val music = lanes(p.allMusic.map { Item(TimelineSel(TrackKind.MUSIC, it.id), it.offsetMs, it.offsetMs + p.musicLength(it), "♪ " + it.title, MusicColor) })

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(height).background(Color(0xFFF1F7FB))
                .pointerInput(Unit) {
                    // Two-finger pinch zooms; one finger is left to the scroller and the bars.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.changes.none { it.pressed }) break
                            if (e.changes.size > 1) {
                                val z = e.calculateZoom()
                                if (z != 1f) { dpPerSec = (dpPerSec * z).coerceIn(8f, 400f); e.changes.forEach { it.consume() } }
                            }
                        }
                    }
                }
        ) {
            val halfPx = with(density) { (maxWidth / 2).toPx() }
            val contentW = with(density) { (halfPx * 2 + total * pxPerMs).toDp() }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.horizontalScroll(scroll).width(contentW)) {
                    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Ruler(total, pxPerMs, halfPx)
                        Track(48.dp) {
                            video.forEach { item ->
                                Bar(c, item, sel, pxPerMs, halfPx, 48.dp, canMove = false) {
                                    val seg = p.segments.first { it.id == item.sel.id }
                                    Thumbs(images, seg.sourceStartMs, seg.durationMs, p.sourceDurationMs)
                                }
                            }
                        }
                        text.forEach { row -> Track(26.dp) { row.forEach { Bar(c, it, sel, pxPerMs, halfPx, 26.dp) } } }
                        if (caps.isNotEmpty()) Track(20.dp) { caps.forEach { Bar(c, it, sel, pxPerMs, halfPx, 20.dp, dark = true) } }
                        voice.forEach { row -> Track(26.dp) { row.forEach { Bar(c, it, sel, pxPerMs, halfPx, 26.dp) } } }
                        music.forEach { row -> Track(26.dp) { row.forEach { Bar(c, it, sel, pxPerMs, halfPx, 26.dp) } } }
                        if (text.isEmpty() && voice.isEmpty() && music.isEmpty())
                            Text("טקסט, הקלטות ומוזיקה יופיעו כאן כשכבות", Modifier.offset { IntOffset(halfPx.toInt(), 0) }, color = Color(0xFF55606B), fontSize = 12.sp)
                    }
                }
            }
            // fixed playhead
            Box(Modifier.align(Alignment.TopCenter).width(2.dp).fillMaxHeight().background(Color(0xFF0B0B0C)))
            // zoom buttons
            Row(Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(50)).background(Color(0xE6FFFFFF))) {
                TextButton(onClick = { dpPerSec = (dpPerSec / 1.5f).coerceAtLeast(8f) }) { Text("−", color = Color(0xFF0B0B0C), fontSize = 18.sp) }
                TextButton(onClick = { dpPerSec = (dpPerSec * 1.5f).coerceAtMost(400f) }) { Text("+", color = Color(0xFF0B0B0C), fontSize = 18.sp) }
            }
        }
    }
}

@Composable
private fun Track(h: Dp, content: @Composable () -> Unit) = Box(Modifier.fillMaxWidth().height(h)) { content() }

@Composable
private fun Ruler(total: Long, pxPerMs: Float, halfPx: Float) {
    val density = LocalDensity.current
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val stepMs = listOf(500L, 1000L, 2000L, 5000L, 10000L, 30000L).first { it * pxPerMs >= with(density) { 36.dp.toPx() } }
        var t = 0L
        while (t <= total) {
            val x = halfPx + t * pxPerMs
            val major = t % (stepMs * 2) == 0L
            drawLine(Color(0xFF9FB0BD), Offset(x, if (major) 0f else size.height * 0.5f), Offset(x, size.height), strokeWidth = 2f)
            t += stepMs
        }
    }
}

@Composable
private fun Thumbs(images: List<ImageBitmap>, srcStart: Long, dur: Long, srcTotal: Long) {
    Canvas(Modifier.fillMaxSize()) {
        if (images.isEmpty()) return@Canvas
        val tileW = images[0].width * (size.height / images[0].height)
        var tx = 0f
        while (tx < size.width) {
            val srcMs = srcStart + ((tx + tileW / 2) / size.width * dur).toLong()
            val idx = (srcMs.toFloat() / srcTotal.coerceAtLeast(1) * images.size).toInt().coerceIn(0, images.size - 1)
            drawImage(images[idx], dstOffset = IntOffset(tx.toInt(), 0), dstSize = IntSize(tileW.toInt() + 1, size.height.toInt()))
            tx += tileW
        }
    }
}

/** A bar: tap selects; when selected, drag moves it (unless [canMove] is false) and the handles trim it. */
@Composable
private fun Bar(
    c: EditorController, item: Item, sel: TimelineSel?, pxPerMs: Float, halfPx: Float, h: Dp,
    canMove: Boolean = true, dark: Boolean = false, content: (@Composable () -> Unit)? = null,
) {
    val density = LocalDensity.current
    val selected = sel == item.sel
    val x = halfPx + item.start * pxPerMs
    val w = ((item.end - item.start) * pxPerMs).coerceAtLeast(6f)
    val curPx by rememberUpdatedState(pxPerMs)
    Box(
        Modifier.offset { IntOffset(x.roundToInt(), 0) }.width(with(density) { w.toDp() }).height(h)
            .padding(horizontal = 1.dp).clip(RoundedCornerShape(6.dp)).background(item.color)
            .then(if (selected) Modifier.border(2.dp, Color(0xFF0B0B0C), RoundedCornerShape(6.dp)) else Modifier)
            .pointerInput(item.sel) { detectTapGestures { c.select(if (c.timelineSel.value == item.sel) null else item.sel) } }
            .then(if (selected && canMove) Modifier.pointerInput(item.sel) {
                var acc = 0f
                detectHorizontalDragGestures(onDragStart = { acc = 0f; c.checkpoint() }) { change, dx ->
                    change.consume()
                    acc += dx / curPx
                    val whole = acc.toLong()
                    if (whole != 0L) { c.moveItem(item.sel, whole); acc -= whole }
                }
            } else Modifier)
    ) {
        content?.invoke()
        if (item.label.isNotEmpty()) Text(
            item.label, Modifier.align(Alignment.CenterStart).padding(horizontal = if (selected) 14.dp else 6.dp),
            color = if (dark || item.color == MusicColor) Color(0xFF0B0B0C) else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Handle(Modifier.align(Alignment.CenterStart), onStart = { c.checkpoint() }) { d -> c.trimItem(item.sel, true, (d / curPx).toLong()) }
            Handle(Modifier.align(Alignment.CenterEnd), onStart = { c.checkpoint() }) { d -> c.trimItem(item.sel, false, (d / curPx).toLong()) }
        }
    }
}

@Composable
private fun Handle(modifier: Modifier, onStart: () -> Unit, onDrag: (Float) -> Unit) {
    val cb by rememberUpdatedState(onDrag)
    Box(
        modifier.width(12.dp).fillMaxHeight().background(Color(0xFF0B0B0C))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { onStart() }) { change, dx -> change.consume(); cb(dx) }
            },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.width(2.dp).height(10.dp).background(Color.White)) }
}

/** Actions for the selected bar (replaces nothing: sits between the timeline and the tool panel). */
@Composable
fun TimelineActions(c: EditorController, p: Project) {
    val sel by c.timelineSel.collectAsState()
    val s = sel ?: return
    val range = p.rangeOf(s) ?: run { c.timelineSel.value = null; return }
    val kindLabel = when (s.kind) { TrackKind.VIDEO -> "קטע וידאו"; TrackKind.TEXT -> "טקסט"; TrackKind.VOICE -> "הקלטה"; TrackKind.MUSIC -> "מוזיקה"; TrackKind.CAPTION -> "כתובית" }
    Column(Modifier.fillMaxWidth().background(Surface2).padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$kindLabel • ${formatTime(range.first)}–${formatTime(range.last)}", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
            ActionButton(Icons.Default.Check, "סיום") { c.timelineSel.value = null }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ActionButton(Icons.Default.ContentCut, "פיצול") { c.splitSelected() }
            ActionButton(Icons.Default.Delete, "מחיקה") { c.deleteSelected() }
            if (s.kind != TrackKind.CAPTION) ActionButton(Icons.Default.ContentCopy, "שכפול") { c.duplicateSelected() }
            if (s.kind != TrackKind.VIDEO) ActionButton(Icons.Default.VerticalAlignCenter, "לסמן") { c.selectedToPlayhead() }
            if (s.kind == TrackKind.VIDEO) {
                ActionButton(Icons.Default.ArrowForward, "מוקדם") { c.moveClip(-1) }
                ActionButton(Icons.Default.ArrowBack, "מאוחר") { c.moveClip(1) }
            }
            if (s.kind == TrackKind.TEXT) ActionButton(Icons.Default.Edit, "עריכה") { c.tab.value = EditorTab.TEXT }
            if (s.kind == TrackKind.CAPTION) ActionButton(Icons.Default.Edit, "עריכה") { c.selectedCaptionId.value = s.id; c.tab.value = EditorTab.CAPTIONS }
        }
        val vol = when (s.kind) {
            TrackKind.VOICE -> p.voiceClips.firstOrNull { it.id == s.id }?.gain?.let { it to 2f }
            TrackKind.MUSIC -> p.allMusic.firstOrNull { it.id == s.id }?.volume?.let { it to 2f }
            else -> null
        }
        if (vol != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("עוצמה ${(vol.first * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(96.dp).padding(start = 8.dp))
            Slider(vol.first, { c.setSelectedVolume(it) }, valueRange = 0f..vol.second, modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 11.sp)
    }
}
