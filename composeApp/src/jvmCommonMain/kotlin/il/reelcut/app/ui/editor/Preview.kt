package il.reelcut.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.EditorTab
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.engine.RecordState
import il.reelcut.app.model.CaptionAnchor
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.Project
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.render.OverlayRenderer
import il.reelcut.app.ui.theme.Accent

/**
 * Live preview: platform video surface + the shared overlay renderer on top (exactly what export draws).
 * Drag/pinch/rotate text layers; drag captions (switches them to free position, kept inside the safe zone).
 */
@Composable
fun VideoPreview(c: EditorController, project: Project, position: Long) {
    val renderer = remember { OverlayRenderer() }
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val selectedId by c.selectedLayerId.collectAsState()
    val safe by c.showSafeZones.collectAsState()
    val tab by c.tab.collectAsState()
    val record by c.record.collectAsState()
    val currentProject by rememberUpdatedState(project)
    val currentSelected by rememberUpdatedState(selectedId)
    var editWord by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val lastCaptionTap = remember { mutableLongStateOf(0L) }
    val ratio = project.videoWidth.toFloat() / project.videoHeight.coerceAtLeast(1)
    val zoom = ExportMath.zoom(project, position)
    val fade = ExportMath.fadeFactor(project, position)

    Box(Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(12.dp)).background(Color.Black).clipToBounds()) {
        LocalPlatformUi.current.VideoSurface(c.player, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom })
        if (fade < 1f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - fade)))
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val hitLayer = currentProject.textLayers.reversed().firstOrNull { l -> renderer.layerBounds[l.id]?.contains(down.position) == true }?.id
                    val hitCaption = hitLayer == null && renderer.captionBounds?.contains(down.position) == true
                    val hitLineId = if (hitCaption) renderer.captionHit?.lineId else null
                    if (hitLayer != null) c.selectedLayerId.value = hitLayer
                    val target = hitLayer ?: currentSelected
                    var moved = false
                    var checkpointed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        val pan = event.calculatePan(); val zoomChange = event.calculateZoom(); val rot = event.calculateRotation()
                        if (!moved && (pan.getDistance() > viewConfiguration.touchSlop / 2 || zoomChange != 1f || rot != 0f)) moved = true
                        if (!moved) continue
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        if (hitCaption) {
                            if (!checkpointed) { c.checkpoint(); checkpointed = true }
                            val move: (CaptionStyle) -> CaptionStyle = { st ->
                                val base = if (st.anchor == CaptionAnchor.FREE) st else st.copy(anchor = CaptionAnchor.FREE, x = st.centerX(), y = st.centerY())
                                base.copy(
                                    x = (base.x + pan.x / w).coerceIn(CaptionStyle.SAFE_LEFT + 0.12f, CaptionStyle.SAFE_RIGHT - 0.12f),
                                    y = (base.y + pan.y / h).coerceIn(CaptionStyle.SAFE_TOP + 0.04f, CaptionStyle.SAFE_BOTTOM - 0.04f),
                                )
                            }
                            if (hitLineId != null && !c.dragAllCaptions.value) c.moveCaption(hitLineId, pan.x / w, pan.y / h)
                            else c.updateStyle(recordUndo = false, transform = move)
                            event.changes.forEach { it.consume() }
                        } else if (target != null && (hitLayer != null || event.changes.size > 1)) {
                            if (!checkpointed) { c.checkpoint(); checkpointed = true }
                            c.updateLayer(target, recordUndo = false) { l ->
                                l.copy(
                                    x = (l.x + pan.x / w).coerceIn(0f, 1f), y = (l.y + pan.y / h).coerceIn(0f, 1f),
                                    scale = (l.scale * zoomChange).coerceIn(0.3f, 4f), rotationDeg = l.rotationDeg + rot,
                                )
                            }
                            event.changes.forEach { it.consume() }
                        }
                    }
                    if (!moved) when {
                        hitLayer != null -> c.tab.value = EditorTab.TEXT
                        hitCaption -> {
                            c.tab.value = EditorTab.CAPTIONS
                            val now = down.uptimeMillis
                            if (now - lastCaptionTap.longValue < viewConfiguration.doubleTapTimeoutMillis) {
                                renderer.wordAt(down.position)?.let { c.player.pause(); editWord = it }
                                lastCaptionTap.longValue = 0L
                            } else lastCaptionTap.longValue = now
                        }
                        else -> c.selectedLayerId.value = null
                    }
                }
            }
        ) {
            renderer.draw(this, measurer, project, position, c.sourcePosition(position), safe, selectedId, selectedCaption = tab == EditorTab.CAPTIONS)
        }
        when (val r = record) {
            is RecordState.Countdown -> Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.Center) {
                Text("${r.n}", fontSize = 96.sp, fontWeight = FontWeight.Black, color = Color.White)
            }
            is RecordState.Recording -> Row(
                Modifier.align(Alignment.TopCenter).padding(8.dp).clip(RoundedCornerShape(50)).background(Color(0xCCFF3B30)).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) { Text("● מקליט ${formatTime(r.elapsedMs)}", color = Color.White, fontWeight = FontWeight.Bold) }
            else -> {}
        }
    }
    editWord?.let { (lineId, idx) ->
        val line = project.captions.firstOrNull { it.id == lineId }
        if (line == null) editWord = null else WordEditDialog(c, line, idx) { editWord = null }
    }
}

/** Double tap on a caption word: fix it by hand (optionally every place the same word appears). */
@Composable
private fun WordEditDialog(c: EditorController, line: il.reelcut.app.model.CaptionLine, index: Int, onClose: () -> Unit) {
    val original = if (index in line.words.indices) line.words[index].text else line.text
    var text by remember(line.id, index) { mutableStateOf(original) }
    var everywhere by remember { mutableStateOf(false) }
    var learn by remember { mutableStateOf(true) }
    val repeats = if (index < 0) 0 else c.project.value?.captions?.sumOf { l -> l.words.count { it.text == original } }?.minus(1) ?: 0
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (index < 0) "תיקון הכתובית" else "תיקון מילה") },
        text = {
            Column {
                if (index >= 0) Text(buildAnnotatedString {
                    line.words.forEachIndexed { k, w ->
                        if (k > 0) append(' ')
                        if (k == index) withStyle(SpanStyle(color = Accent, fontWeight = FontWeight.Bold)) { append(w.text) } else append(w.text)
                    }
                }, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                AppTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = index >= 0)
                Text("רווח מפצל למילים נפרדות. שדה ריק מוחק את המילה.", style = MaterialTheme.typography.labelSmall)
                if (index >= 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(learn, { learn = it })
                    Text("לזכור לתמלולים הבאים")
                }
                if (repeats > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(everywhere, { everywhere = it })
                    Text("לתקן בכל המקומות ($repeats נוספים)")
                }
            }
        },
        confirmButton = { TextButton(onClick = { if (text != original || everywhere) c.editCaptionWord(line.id, index, text, everywhere, learn); onClose() }) { Text("שמירה") } },
        dismissButton = { TextButton(onClick = onClose) { Text("ביטול") } },
    )
}
