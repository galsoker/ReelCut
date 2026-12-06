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
                            c.updateStyle(recordUndo = false) { st ->
                                val base = if (st.anchor == CaptionAnchor.FREE) st else st.copy(anchor = CaptionAnchor.FREE, x = st.centerX(), y = st.centerY())
                                base.copy(
                                    x = (base.x + pan.x / w).coerceIn(CaptionStyle.SAFE_LEFT + 0.12f, CaptionStyle.SAFE_RIGHT - 0.12f),
                                    y = (base.y + pan.y / h).coerceIn(CaptionStyle.SAFE_TOP + 0.04f, CaptionStyle.SAFE_BOTTOM - 0.04f),
                                )
                            }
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
                        hitCaption -> c.tab.value = EditorTab.CAPTIONS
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
}
