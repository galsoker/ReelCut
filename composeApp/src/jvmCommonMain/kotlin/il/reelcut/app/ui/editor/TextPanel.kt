package il.reelcut.app.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.model.AnimIn
import il.reelcut.app.model.AnimOut
import il.reelcut.app.model.Project
import il.reelcut.app.model.TextBackground
import il.reelcut.app.model.TextDirectionMode
import il.reelcut.app.model.TextIcon
import il.reelcut.app.model.TextLayer
import il.reelcut.app.ui.theme.TextDim
import kotlin.math.roundToInt

@Composable
fun TextPanel(c: EditorController, p: Project, position: Long) {
    val selectedId by c.selectedLayerId.collectAsState()
    val layer = p.textLayers.firstOrNull { it.id == selectedId }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { c.addTextLayer("טקסט חדש") }, label = { Text("טקסט") }, leadingIcon = { Icon(Icons.Default.Add, null) })
        AssistChip(onClick = { c.addTextLayer("POV: ") { it.copy(y = 0.16f, background = TextBackground.ROUNDED, backgroundColor = 0xF2FFFFFF.toInt(), color = 0xFF000000.toInt(), shadow = false) } }, label = { Text("POV:") })
        // CTA pill: white rounded button with a link icon, like "הרשמה כמנוי 🔗".
        AssistChip(onClick = {
            c.addTextLayer("הרשמה כמנוי") {
                it.copy(fontId = "heebo_400", sizeFraction = 0.036f, y = 0.72f, background = TextBackground.ROUNDED, backgroundColor = 0xFFFFFFFF.toInt(),
                    color = 0xFF111111.toInt(), shadow = false, icon = TextIcon.LINK, iconColor = 0xFF1E88FF.toInt(), animIn = AnimIn.POP)
            }
        }, label = { Text("כפתור קריאה לפעולה") }, leadingIcon = { Icon(Icons.Default.Link, null) })
        AssistChip(onClick = { c.addTextLayer("השמלה מ-") { it.copy(fontId = "rubik_500", sizeFraction = 0.035f, y = 0.5f, x = 0.32f, background = TextBackground.ROUNDED, animIn = AnimIn.SLIDE_UP) } }, label = { Text("הערה על הלוק") })
        AssistChip(onClick = { c.addTextLayer("כותרת") { it.copy(fontId = "secular_one", sizeFraction = 0.075f, outline = true, shadow = false, y = 0.3f) } }, label = { Text("כותרת גדולה") })
        AssistChip(onClick = { c.addTextLayer("כתב יד") { it.copy(fontId = "amatic", sizeFraction = 0.07f, animIn = AnimIn.TYPEWRITER) } }, label = { Text("כתב יד") })
    }
    if (p.textLayers.isNotEmpty()) {
        SectionTitle("שכבות – גררו בתצוגה להזזה, צבטו להגדלה וסיבוב")
        ChipRow(p.textLayers, layer, { it.text.take(14).ifBlank { "(ריק)" } }) { c.selectedLayerId.value = it.id }
    }
    if (layer == null) {
        Spacer(Modifier.height(8.dp))
        Text("הוסיפו טקסט צף או בחרו שכבה קיימת כדי לערוך אותה.", color = TextDim, style = MaterialTheme.typography.bodySmall)
        return
    }
    LayerEditor(c, layer, position, p.outputDurationMs)
}

@Composable
private fun LayerEditor(c: EditorController, l: TextLayer, position: Long, total: Long) {
    var text by remember(l.id) { mutableStateOf(l.text) }
    var typed by remember(l.id) { mutableStateOf(false) }
    fun upd(undo: Boolean = true, t: (TextLayer) -> TextLayer) = c.updateLayer(l.id, undo, t)
    SectionTitle("טקסט")
    AppTextField(text, { if (!typed) { c.checkpoint(); typed = true }; text = it; upd(false) { layer -> layer.copy(text = it) } }, Modifier.fillMaxWidth())
    SectionTitle("גופן")
    FontRow(l.fontId) { f -> upd { it.copy(fontId = f) } }
    CommitSlider("גודל", l.sizeFraction, 0.02f..0.12f, { "${(it * 1000).roundToInt()}" }) { v -> upd { it.copy(sizeFraction = v) } }
    CommitSlider("סיבוב", l.rotationDeg, -45f..45f, { "${it.roundToInt()}°" }) { v -> upd { it.copy(rotationDeg = v) } }
    SectionTitle("צבע")
    ColorRow(l.color, { col -> upd { it.copy(color = col) } })
    SectionTitle("רקע")
    ChipRow(TextBackground.entries, l.background, { when (it) { TextBackground.NONE -> "ללא"; TextBackground.BOX -> "מלבן"; TextBackground.ROUNDED -> "מעוגל / כפתור" } }) { b -> upd { it.copy(background = b) } }
    if (l.background != TextBackground.NONE) { Spacer(Modifier.height(6.dp)); ColorRow(l.backgroundColor, { col -> upd { it.copy(backgroundColor = col) } }, alphaOverride = 0xF2) }
    SectionTitle("אייקון בסוף הטקסט")
    ChipRow(TextIcon.entries, l.icon, { it.label }) { ic -> upd { it.copy(icon = ic) } }
    if (l.icon != TextIcon.NONE) { Spacer(Modifier.height(6.dp)); ColorRow(l.iconColor, { col -> upd { it.copy(iconColor = col) } }) }
    SwitchRow("צל", l.shadow) { b -> upd { it.copy(shadow = b) } }
    SwitchRow("מתאר (Outline)", l.outline) { b -> upd { it.copy(outline = b) } }
    if (l.outline) ColorRow(l.outlineColor, { col -> upd { it.copy(outlineColor = col) } })
    SectionTitle("אנימציית כניסה")
    ChipRow(AnimIn.entries, l.animIn, { when (it) { AnimIn.NONE -> "ללא"; AnimIn.FADE -> "דהייה"; AnimIn.POP -> "קפיצה"; AnimIn.SLIDE_UP -> "החלקה למעלה"; AnimIn.TYPEWRITER -> "מכונת כתיבה" } }) { a -> upd { it.copy(animIn = a) } }
    SectionTitle("אנימציית יציאה")
    ChipRow(AnimOut.entries, l.animOut, { when (it) { AnimOut.NONE -> "ללא"; AnimOut.FADE -> "דהייה"; AnimOut.POP -> "התכווצות"; AnimOut.SLIDE_DOWN -> "החלקה למטה" } }) { a -> upd { it.copy(animOut = a) } }
    SectionTitle("זמן על המסך: ${formatTime(l.startMs)} – ${formatTime(l.endMs)}")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { upd { it.copy(startMs = position.coerceAtMost(it.endMs - 200)) } }) { Text("התחלה כאן") }
        OutlinedButton(onClick = { upd { it.copy(endMs = position.coerceAtLeast(it.startMs + 200)) } }) { Text("סוף כאן") }
        TextButton(onClick = { upd { it.copy(startMs = 0, endMs = total) } }) { Text("כל הסרטון") }
    }
    SectionTitle("כיוון טקסט")
    ChipRow(TextDirectionMode.entries, l.direction, { when (it) { TextDirectionMode.AUTO -> "אוטומטי"; TextDirectionMode.RTL -> "ימין לשמאל"; TextDirectionMode.LTR -> "שמאל לימין" } }) { d -> upd { it.copy(direction = d) } }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { c.duplicateLayer(l.id) }) { Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(4.dp)); Text("שכפול") }
        TextButton(onClick = { c.deleteLayer(l.id) }) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(4.dp)); Text("מחיקה") }
    }
}
