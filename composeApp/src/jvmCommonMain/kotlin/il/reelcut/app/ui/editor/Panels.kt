package il.reelcut.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.RecordState
import il.reelcut.app.engine.TaskState
import il.reelcut.app.model.ColorFilters
import il.reelcut.app.model.Project
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Green
import il.reelcut.app.ui.theme.Surface2
import il.reelcut.app.ui.theme.TextDim
import kotlin.math.roundToInt

// ============================================================ EDIT

@Composable
fun EditPanel(c: EditorController, p: Project) {
    val sel by c.selectedSegment.collectAsState()
    val i = sel.coerceIn(0, (p.segments.size - 1).coerceAtLeast(0))
    val seg = p.segments.getOrNull(i) ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = c::splitAtPlayhead, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Icon(Icons.Default.ContentCut, null); Spacer(Modifier.width(6.dp)); Text("פיצול כאן") }
        OutlinedButton(onClick = { c.deleteSegment(i) }, enabled = p.segments.size > 1) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(6.dp)); Text("מחיקת קטע") }
    }
    SectionTitle("קיצוץ קטע ${i + 1} מתוך ${p.segments.size}  •  ${formatTime(seg.durationMs)}")
    var range by remember(seg.id, seg.sourceStartMs, seg.sourceEndMs) { mutableStateOf(seg.sourceStartMs.toFloat()..seg.sourceEndMs.toFloat()) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        RangeSlider(value = range, onValueChange = { r -> if (r.endInclusive - r.start >= 300f) range = r },
            onValueChangeFinished = { c.setSegmentRange(i, range.start.toLong(), range.endInclusive.toLong()) },
            valueRange = 0f..p.sourceDurationMs.toFloat().coerceAtLeast(1f))
    }
    Row {
        Text("התחלה ${formatTime(range.start.toLong())}", color = TextDim, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
        Text("סוף ${formatTime(range.endInclusive.toLong())}", color = TextDim, style = MaterialTheme.typography.labelMedium)
    }
    SectionTitle("שמע מקורי")
    CommitSlider("עוצמת הסרטון המקורי", p.originalVolume, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.update { it.copy(originalVolume = v) } }
    OutlinedButton(onClick = { c.update { it.copy(originalVolume = if (it.originalVolume > 0f) 0f else 1f) } }) { Text(if (p.originalVolume > 0f) "השתקה" else "ביטול השתקה") }
    CleanAudioCard(c, p)
    BackgroundCard(c, p)
    Spacer(Modifier.height(8.dp))
    Text("טיפ: גררו על ציר הזמן כדי לנווט. במחשב: רווח לניגון, חיצים לקפיצה, S לפיצול.", color = TextDim, style = MaterialTheme.typography.labelSmall)
}

// ============================================================ FILTERS

private data class Look(val name: String, val f: ColorFilters)
private val looks = listOf(
    Look("טבעי", ColorFilters()), Look("בהיר", ColorFilters(0.06f, 0.05f, 8f)), Look("חי", ColorFilters(0f, 0.12f, 25f)),
    Look("דרמטי", ColorFilters(-0.04f, 0.25f, -10f)), Look("רך", ColorFilters(0.04f, -0.12f, -8f)), Look("שחור-לבן", ColorFilters(0f, 0.1f, -100f)),
)

@Composable
fun FiltersPanel(c: EditorController, p: Project) {
    SectionTitle("מראה מוכן")
    ChipRow(looks, looks.firstOrNull { it.f == p.filters.copy(sharpen = 0f, denoise = 0f, lowLight = 0f) }, { it.name }) { lk ->
        c.update { it.copy(filters = lk.f.copy(sharpen = it.filters.sharpen, denoise = it.filters.denoise, lowLight = it.filters.lowLight)) }
    }
    SectionTitle("כוונון")
    CommitSlider("בהירות", p.filters.brightness, -0.5f..0.5f, { "${(it * 200).roundToInt()}" }) { v -> c.update { it.copy(filters = it.filters.copy(brightness = v)) } }
    CommitSlider("ניגודיות", p.filters.contrast, -0.5f..0.5f, { "${(it * 200).roundToInt()}" }) { v -> c.update { it.copy(filters = it.filters.copy(contrast = v)) } }
    CommitSlider("רוויה", p.filters.saturation, -100f..100f, { "${it.roundToInt()}" }) { v -> c.update { it.copy(filters = it.filters.copy(saturation = v)) } }
    SectionTitle("שיפור איכות (AI)")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { c.update { it.copy(filters = it.filters.copy(sharpen = 0.5f, denoise = 0.4f, lowLight = 0f)) } }) { Text("שיפור אוטומטי") }
        OutlinedButton(onClick = { c.update { it.copy(filters = it.filters.copy(sharpen = 0.35f, denoise = 0.6f, lowLight = 0.6f)) } }) { Text("צילום חשוך") }
    }
    CommitSlider("חדות", p.filters.sharpen, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.update { it.copy(filters = it.filters.copy(sharpen = v)) } }
    CommitSlider("ניקוי גרעיניות", p.filters.denoise, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.update { it.copy(filters = it.filters.copy(denoise = v)) } }
    CommitSlider("הבהרת צילום חשוך", p.filters.lowLight, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.update { it.copy(filters = it.filters.copy(lowLight = v)) } }
    SectionTitle("תנועה ומעברים")
    SwitchRow("כניסה מהשחור (Fade-in)", p.motion.fadeIn) { b -> c.update { it.copy(motion = it.motion.copy(fadeIn = b)) } }
    SwitchRow("יציאה לשחור (Fade-out)", p.motion.fadeOut) { b -> c.update { it.copy(motion = it.motion.copy(fadeOut = b)) } }
    SwitchRow("זום איטי עדין", p.motion.slowZoom, "התקרבות של 8% לאורך הסרטון") { b -> c.update { it.copy(motion = it.motion.copy(slowZoom = b)) } }
}

// ============================================================ VOICE

@Composable
fun VoicePanel(c: EditorController, p: Project) {
    val ui = LocalPlatformUi.current
    val record by c.record.collectAsState()
    val denoise by c.denoiseVoice.collectAsState()
    val task by c.audioTask.collectAsState()
    val sil by c.silenceSettings.collectAsState()
    val askMic = ui.rememberMicPermission { c.startRecording() }
    val pickAudio = ui.rememberFilePicker(listOf("audio/*", "video/*")) { f -> if (f != null) c.importVoice(f) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        val recording = record is RecordState.Recording || record is RecordState.Countdown
        FilledIconButton(
            onClick = { if (recording) c.stopRecording() else askMic() }, enabled = record !is RecordState.Processing,
            modifier = Modifier.size(64.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFFF3B30)),
        ) { Icon(if (recording) Icons.Default.Stop else Icons.Default.Mic, if (recording) "עצירה" else "הקלטה", Modifier.size(32.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            when (val r = record) {
                RecordState.Idle -> { Text("הקלטת וייסאובר", style = MaterialTheme.typography.titleSmall); Text("מתחילה מהמיקום הנוכחי, אחרי ספירה 3-2-1", color = TextDim, style = MaterialTheme.typography.labelSmall) }
                is RecordState.Countdown -> Text("מתחילים בעוד ${r.n}…", style = MaterialTheme.typography.titleSmall)
                is RecordState.Recording -> { Text("מקליט… ${formatTime(r.elapsedMs)}", color = Color(0xFFFF6B60), style = MaterialTheme.typography.titleSmall); LinearProgressIndicator(progress = { (r.level * 6f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), color = Green) }
                is RecordState.Processing -> { Text(r.stage, style = MaterialTheme.typography.titleSmall); LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = pickAudio, enabled = record == RecordState.Idle) { Icon(Icons.Default.AudioFile, null); Spacer(Modifier.width(6.dp)); Text("העלאת קובץ קול") }
    SwitchRow("סינון רעשי רקע", denoise, "מזגן, מאוורר, רחש ורוח (חל על הקלטות חדשות)") { c.denoiseVoice.value = it }
    SwitchRow("הנמכת הסרטון המקורי בזמן דיבור (Ducking)", p.duckingEnabled) { b -> c.update { it.copy(duckingEnabled = b) } }
    if (p.duckingEnabled) CommitSlider("עוצמת המקור בזמן דיבור", p.duckLevel, 0f..0.8f, { "${(it * 100).roundToInt()}%" }) { v -> c.update { it.copy(duckLevel = v) } }

    // ---------------- dead-air removal
    SectionTitle("הסרת קטעים מתים ורצף דיבור")
    Text("מזהה שתיקות ארוכות, נשימות כבדות ורעש ריק, ומחבר את הדיבור ברצף עם מעבר רך (בלי קליקים).", color = TextDim, style = MaterialTheme.typography.labelSmall)
    CommitSlider("להסיר שתיקות ארוכות מ-", sil.minSilenceMs.toFloat(), 200f..1500f, { "%.2f שנ'".format(it / 1000f) }) { v -> c.silenceSettings.value = sil.copy(minSilenceMs = v.roundToInt()) }
    CommitSlider("מרווח נשימה טבעי שנשאר", sil.keepPaddingMs.toFloat(), 40f..300f, { "%.2f שנ'".format(it / 1000f) }) { v -> c.silenceSettings.value = sil.copy(keepPaddingMs = v.roundToInt()) }
    CommitSlider("רגישות (נמוך = שומר דיבור שקט)", sil.sensitivityDb, 4f..20f, { "${it.roundToInt()} dB" }) { v -> c.silenceSettings.value = sil.copy(sensitivityDb = v) }
    SwitchRow("להסיר גם נשימות כבדות", sil.removeBreaths) { c.silenceSettings.value = sil.copy(removeBreaths = it) }
    when (val t = task) {
        is TaskState.Running -> { Text(t.stage); LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) }
        is TaskState.Error -> Text(t.message, color = Accent)
        TaskState.Idle -> {}
    }

    if (p.voiceClips.isNotEmpty()) SectionTitle("קטעי קול (${p.voiceClips.size})")
    p.voiceClips.forEach { clip ->
        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Green)); Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("${clip.label} • מ-${formatTime(clip.offsetMs)} • ${formatTime(clip.durationMs)}", style = MaterialTheme.typography.bodyMedium)
                    if (clip.removedMs > 0) Text("הוסרו ${formatTime(clip.removedMs)} של שקט", color = Green, style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = { c.deleteVoiceClip(clip.id) }) { Icon(Icons.Default.Delete, "מחיקה") }
            }
            c.voiceWarning(clip)?.let { Text(it, color = Color(0xFFFF9500), style = MaterialTheme.typography.labelSmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { c.removeSilences(clip.id) }, enabled = task !is TaskState.Running) { Icon(Icons.Default.FastForward, null); Spacer(Modifier.width(4.dp)); Text("הסרת שתיקות") }
                if (clip.originalFileName != null) TextButton(onClick = { c.restoreOriginalVoice(clip.id) }) { Icon(Icons.Default.Restore, null); Text("מקור") }
                IconButton(onClick = { c.alignVoiceToStart(clip.id) }) { Icon(Icons.Default.VerticalAlignTop, "יישור להתחלת הסרטון") }
                IconButton(onClick = { c.moveVoiceToPlayhead(clip.id) }) { Icon(Icons.Default.MyLocation, "הזזה למיקום הנוכחי") }
            }
        }
    }
    Text("טיפ: הקליטו עם אוזניות כדי לשמוע את הסרטון בלי שהמיקרופון יקלוט אותו.", color = TextDim, style = MaterialTheme.typography.labelSmall)
}


/** Voice clean-up of the video's own sound: noise (RNNoise), voice isolation, echo removal. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CleanAudioCard(c: EditorController, p: il.reelcut.app.model.Project) {
    val task by c.audioTask.collectAsState()
    var modes by remember { mutableStateOf(setOf(il.reelcut.app.audio.AudioCleaner.Mode.NOISE)) }
    SectionTitle("ניקוי קול (AI, בטלפון)")
    p.cleanedLabel?.let { Text("פעיל: $it", color = Accent, style = MaterialTheme.typography.labelLarge) }
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        il.reelcut.app.audio.AudioCleaner.Mode.entries.forEach { m ->
            FilterChip(m in modes, { modes = if (m in modes) modes - m else modes + m }, label = { Text(m.label) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = il.reelcut.app.ui.theme.Ink))
        }
    }
    Text("ניקוי רעשים: מזגן, מאוורר, רוח, רחוב. בידוד קול: משאיר רק את הדיבור (מוזיקה ברקע נחלשת מאוד). הסרת הד: חדר ריק או אמבטיה.",
        color = TextDim, style = MaterialTheme.typography.labelSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { c.cleanOriginalAudio(modes) }, enabled = modes.isNotEmpty() && task !is TaskState.Running) { Text("ניקוי הקול") }
        if (p.cleanedAudio != null) OutlinedButton(onClick = { c.restoreOriginalAudio() }) { Text("החזרת המקור") }
    }
}


/** Background removal behind the person: blur, a colour or an image. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BackgroundCard(c: EditorController, p: il.reelcut.app.model.Project) {
    val task by c.audioTask.collectAsState()
    val bg = p.bgRemoval
    val pickImage = il.reelcut.app.platform.LocalPlatformUi.current.rememberFilePicker(listOf("image/*")) { f -> if (f != null) c.setBgImage(f) }
    SectionTitle("הסרת רקע (AI, בלי מסך ירוק)")
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        il.reelcut.app.model.BgMode.entries.forEach { m ->
            FilterChip(bg?.mode == m, {
                when {
                    m == il.reelcut.app.model.BgMode.IMAGE && bg != null -> pickImage()
                    else -> c.removeBackground(m)
                }
            }, label = { Text(m.label) }, enabled = task !is TaskState.Running,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = il.reelcut.app.ui.theme.Ink))
        }
    }
    if (bg != null && bg.mode == il.reelcut.app.model.BgMode.COLOR) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            listOf(0xFFFFFFFF, 0xFFE0F2FE, 0xFF0284C7, 0xFF111111, 0xFF16A34A, 0xFFFDE68A).forEach { col ->
                androidx.compose.foundation.layout.Box(Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.graphics.Color(col))
                    .border(if (bg.color == col.toInt()) 3.dp else 1.dp, if (bg.color == col.toInt()) Accent else androidx.compose.ui.graphics.Color(0x33000000), androidx.compose.foundation.shape.CircleShape)
                    .clickable { c.setBgColor(col.toInt()) })
            }
        }
    }
    Text(if (bg == null) "הזיהוי רץ פעם אחת על כל הסרטון (בטלפון: כמה דקות לסרטון של חצי דקה). אחר כך מחליפים רקע מיד."
        else "פעיל: ${bg.mode.label}. בתמונה: בוחרים \"תמונה\" שוב כדי להחליף.", color = TextDim, style = MaterialTheme.typography.labelSmall)
    if (bg != null) OutlinedButton(onClick = { c.clearBackground() }) { Text("ביטול הסרת הרקע") }
}
