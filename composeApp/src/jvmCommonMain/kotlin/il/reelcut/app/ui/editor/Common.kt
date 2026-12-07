package il.reelcut.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import il.reelcut.app.render.AppFonts
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.TextDim
import java.util.Locale

fun formatTime(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d.%d", t / 60000, (t % 60000) / 1000, (t % 1000) / 100)
}

/** True while one of our text fields has focus, so keyboard shortcuts (space, delete, arrows) don't fire. */
object Typing { @Volatile var active = 0 }

@Composable
fun AppTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null, singleLine: Boolean = false, minLines: Int = 1, maxLines: Int = 4) {
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onValueChange,
        modifier = modifier.onFocusChanged { f ->
            if (f.isFocused != focused) { focused = f.isFocused; Typing.active += if (f.isFocused) 1 else -1 }
        },
        label = label?.let { { Text(it) } },
        singleLine = singleLine, minLines = minLines, maxLines = maxLines,
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
    )
}

val Palette = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFFFFD400, 0xFFFF2D6F, 0xFFFF3B30, 0xFFFF9500,
    0xFF34C759, 0xFF00C7BE, 0xFF00E5FF, 0xFF1E88FF, 0xFF7C4DFF, 0xFF8E8E93,
).map { it.toInt() }

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

@Composable
fun ColorRow(selected: Int, onPick: (Int) -> Unit, alphaOverride: Int? = null) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Palette.forEach { c ->
            val color = if (alphaOverride != null) (c and 0x00FFFFFF) or (alphaOverride shl 24) else c
            val isSel = (selected and 0x00FFFFFF) == (c and 0x00FFFFFF)
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                    .border(BorderStroke(if (isSel) 3.dp else 1.dp, if (isSel) Accent else Color(0x55000000)), CircleShape)
                    .clickable { onPick(color) }
            )
        }
    }
}

@Composable
fun <T> ChipRow(options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(
                selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = il.reelcut.app.ui.theme.Ink),
            )
        }
    }
}

/** Font picker: every chip is written in its own font. */
@Composable
fun FontRow(selectedId: String, onSelect: (String) -> Unit) {
    val sel = AppFonts.option(selectedId).id
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppFonts.options.forEach { f ->
            FilterChip(
                selected = f.id == sel, onClick = { onSelect(f.id) },
                label = { Text("אבג Abc", style = TextStyle(fontFamily = AppFonts.family(f.id), fontWeight = AppFonts.weight(f.id))) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = il.reelcut.app.ui.theme.Ink),
            )
        }
    }
}

/** Slider that tracks locally while dragging and commits once on release (one undo step). */
@Composable
fun CommitSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: (Float) -> String, onCommit: (Float) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(value) }
    val shown = if (dragging) local else value
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(valueText(shown), color = TextDim, style = MaterialTheme.typography.labelMedium)
        }
        Slider(value = shown, onValueChange = { dragging = true; local = it }, onValueChangeFinished = { dragging = false; onCommit(local) }, valueRange = range)
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (sub != null) Text(sub, color = TextDim, style = MaterialTheme.typography.labelSmall)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
