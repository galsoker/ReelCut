package il.reelcut.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.model.Project
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Accent2

/** Clips with thumbnails, caption marks, text bars, voiceover bars, music bar. Time runs left → right. */
@Composable
fun Timeline(c: EditorController, project: Project, position: Long, height: Dp = 104.dp) {
    val images by c.thumbs.collectAsState()
    val selectedSeg by c.selectedSegment.collectAsState()
    val selectedLayer by c.selectedLayerId.collectAsState()
    val mapper = remember(project.segments) { TimeMapper(project.segments) }
    val current by rememberUpdatedState(project)
    val currentMapper by rememberUpdatedState(mapper)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            Modifier.fillMaxWidth().height(height).padding(horizontal = 16.dp, vertical = 6.dp)
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        val t = (o.x / size.width * current.outputDurationMs).toLong().coerceIn(0, current.outputDurationMs)
                        c.seekTo(t); c.selectedSegment.value = currentMapper.locate(t).first
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(onDragStart = { c.player.pause() }) { change, _ ->
                        c.seekTo((change.position.x / size.width * current.outputDurationMs).toLong().coerceIn(0, current.outputDurationMs))
                    }
                }
        ) {
            val total = project.outputDurationMs.coerceAtLeast(1).toFloat()
            val w = size.width
            val stripH = size.height * 0.52f
            fun x(ms: Long) = ms / total * w
            project.segments.forEachIndexed { i, seg ->
                val x0 = x(mapper.segmentOutputStarts[i]) + 1.5f
                val x1 = x(mapper.segmentOutputStarts[i] + seg.durationMs) - 1.5f
                if (x1 <= x0) return@forEachIndexed
                drawRoundRect(Color(0xFF2A2A33), Offset(x0, 0f), Size(x1 - x0, stripH), CornerRadius(10f))
                if (images.isNotEmpty()) clipRect(x0, 0f, x1, stripH) {
                    val tileW = images[0].width * (stripH / images[0].height)
                    var tx = x0
                    while (tx < x1) {
                        val srcMs = seg.sourceStartMs + ((tx - x0 + tileW / 2) / (x1 - x0) * seg.durationMs).toLong()
                        val idx = (srcMs.toFloat() / project.sourceDurationMs.coerceAtLeast(1) * images.size).toInt().coerceIn(0, images.size - 1)
                        drawImage(images[idx], dstOffset = IntOffset(tx.toInt(), 0), dstSize = IntSize(tileW.toInt() + 1, stripH.toInt()))
                        tx += tileW
                    }
                }
                if (i == selectedSeg) drawRoundRect(Accent, Offset(x0, 0f), Size(x1 - x0, stripH), CornerRadius(10f), style = Stroke(5f))
            }
            val row = (size.height - stripH - 6f) / 4
            val capY = stripH + 4f
            project.captions.forEach { cap ->
                mapper.sourceRangeToOutput(cap.startMs, cap.endMs).forEach { r ->
                    drawRect(Color(0xFFFFD400), Offset(x(r.first), capY), Size((x(r.last) - x(r.first)).coerceAtLeast(2f), row * 0.45f))
                }
            }
            val textY = capY + row
            project.textLayers.forEach { l ->
                drawRoundRect(if (l.id == selectedLayer) Accent else Accent2, Offset(x(l.startMs), textY), Size((x(l.endMs) - x(l.startMs)).coerceAtLeast(4f), row * 0.7f), CornerRadius(5f))
            }
            val voiceY = textY + row
            project.voiceClips.forEach { v ->
                drawRoundRect(Color(0xFF34C759), Offset(x(v.offsetMs), voiceY), Size((x(v.offsetMs + v.durationMs) - x(v.offsetMs)).coerceAtLeast(4f), row * 0.7f), CornerRadius(5f))
            }
            project.music?.let { drawRoundRect(Color(0xFF00C7BE), Offset(0f, voiceY + row), Size(w, row * 0.7f), CornerRadius(5f)) }
            val px = x(position)
            drawLine(Color.White, Offset(px, -2f), Offset(px, size.height), strokeWidth = 4f)
            drawCircle(Color.White, 7f, Offset(px, -2f))
        }
    }
}
