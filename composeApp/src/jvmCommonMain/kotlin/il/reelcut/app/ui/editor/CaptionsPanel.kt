package il.reelcut.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.TaskState
import il.reelcut.app.model.CaptionAlign
import il.reelcut.app.model.CaptionAnchor
import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionPreset
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.HighlightMode
import il.reelcut.app.model.Project
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Accent2
import il.reelcut.app.ui.theme.Surface2
import il.reelcut.app.ui.theme.TextDim
import il.reelcut.app.whisper.ModelManager
import il.reelcut.app.whisper.SpeechLanguage
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaptionsPanel(c: EditorController, p: Project) {
    val ui = LocalPlatformUi.current
    val modelState by c.models.state.collectAsState()
    val task by c.transcription.collectAsState()
    val selectedId by c.selectedCaptionId.collectAsState()
    val position by c.position.collectAsState()
    var language by rememberSaveable { mutableStateOf(SpeechLanguage.HEBREW) }
    var mode by rememberSaveable { mutableStateOf(0) }   // 0 fast, 1 Turbo, 2 AI (multi-engine + alignment)
    val accurate = mode == 1
    var editing by remember { mutableStateOf<String?>(null) }
    var importProgress by remember { mutableStateOf<Float?>(null) }
    var importFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pickModel = ui.rememberFilePicker(listOf("*/*")) { f ->
        if (f != null) scope.launch { importProgress = 0f; importFailed = !c.models.importModel(f) { importProgress = it }; importProgress = null }
    }
    val pickSubs = ui.rememberFilePicker(listOf("application/x-subrip", "text/vtt", "text/*")) { f -> if (f != null) c.importSubtitles(f.readText()) }
    val saveText = ui.rememberTextSaver { ok -> c.say(if (ok) "הקובץ נשמר" else "השמירה בוטלה") }

    // ---------------- model + transcription
    val builtIn by c.models.builtIn.collectAsState()
    val seconds by c.transcribeSeconds.collectAsState()
    val bigReady = modelState is ModelManager.State.Ready
    val running = task as? TaskState.Running
    if (running != null) {
        Text("${running.stage}  ${seconds} שנ'", style = MaterialTheme.typography.titleSmall)
        // whisper reports progress per 30 s window: short clips jump from 0 to 100, so show motion meanwhile.
        if (running.progress <= 0.13f || running.progress >= 0.98f) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        else LinearProgressIndicator(progress = { running.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        TextButton(onClick = c::cancelTranscription) { Text("ביטול") }
    } else {
        Text("כתוביות אוטומטיות – בלי אינטרנט", style = MaterialTheme.typography.titleMedium)
        if (task is TaskState.Error) { Text((task as TaskState.Error).message, color = Accent); TextButton(onClick = c::dismissTranscriptionError) { Text("סגירה") } }
        ChipRow(listOf(0, 1, 2), mode, { when (it) { 0 -> "מהיר (מובנה)"; 1 -> "דיוק מרבי (870MB)"; else -> "AI מדויק" } }) { mode = it }
        Text(
            when (mode) {
                1 -> "מודל ivrit.ai Turbo: הכי מדויק, אבל בטלפון לוקח דקות. במחשב מהיר."
                2 -> "שני המנועים (Ozen + Turbo אם הורד) משווים זה לזה, Gemini בודק אם הוגדר מפתח, ואז כל מילה מסונכרנת לאודיו. מילים מפוקפקות מסומנות לבדיקה."
                else -> "מודל עברי קל שמובנה באפליקציה: סרטון של דקה תוך שניות."
            },
            color = TextDim, style = MaterialTheme.typography.labelSmall,
        )
        if (mode == 2) {
            if (!bigReady) Text("בלי המודל הגדול ירוץ רק מנוע אחד (Ozen) + Gemini + סנכרון. להשוואה מלאה הורידו את המודל הגדול בלשונית \"דיוק מרבי\".", color = TextDim, style = MaterialTheme.typography.labelSmall)
            GeminiKeyCard()
        }
        Spacer(Modifier.height(6.dp))
        ChipRow(SpeechLanguage.entries, language, { it.label }) { language = it }
        val needsDownload = (accurate && !bigReady) || (!accurate && builtIn == null && !bigReady)
        if (needsDownload) when (val s = modelState) {
            is ModelManager.State.Downloading -> {
                Text("מוריד את המודל הגדול…", style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Text("${s.downloadedBytes / 1_000_000}MB מתוך ${s.totalBytes / 1_000_000}MB • אפשר להמשיך לערוך", color = TextDim, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { c.models.cancelDownload() }) { Text("עצירה (אפשר להמשיך אחר כך)") }
            }
            else -> {
                if (s is ModelManager.State.Failed) Text(s.message, color = Accent, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { c.models.startDownload() }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("הורדת המודל הגדול") }
                    OutlinedButton(onClick = pickModel) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("ייבוא קובץ מודל") }
                }
                importProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) }
                if (importFailed) Text("הקובץ שנבחר אינו מודל whisper.cpp (ggml) תקין.", color = Accent, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Button(onClick = { if (mode == 2) c.transcribeAi(language) else c.transcribe(language, accurate) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                Icon(Icons.Default.AutoAwesome, null); Spacer(Modifier.width(8.dp))
                Text(if (p.captions.isEmpty()) "יצירת כתוביות אוטומטיות" else "תמלול מחדש (יחליף את הקיימות)")
            }
        }
    }

    if (p.captions.isNotEmpty()) ReviewCard(c, p)
    if (p.captions.isNotEmpty()) {
        Text("טיפ: לחיצה כפולה על מילה בתצוגה מתקנת אותה. גרירה מזיזה את הכתובית.", color = TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        CurrentCaptionCard(c, p, position)
    }
    DictionaryCard()
    if (p.captions.isNotEmpty()) FillerCard(c, p)

    // ---------------- import / export
    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = pickSubs) { Icon(Icons.Default.Upload, null); Spacer(Modifier.width(4.dp)); Text("ייבוא SRT/VTT") }
        if (p.captions.isNotEmpty()) {
            TextButton(onClick = { saveText("captions.srt", "application/x-subrip", c.exportSrt()) }) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(4.dp)); Text("SRT") }
            TextButton(onClick = { saveText("captions.vtt", "text/vtt", c.exportVtt(karaoke = false)) }) { Text("VTT") }
            TextButton(onClick = { saveText("captions_karaoke.vtt", "text/vtt", c.exportVtt(karaoke = true)) }) { Text("VTT קריוקי") }
        }
    }
    if (p.captions.isEmpty()) return

    SwitchRow("צריבת כתוביות בסרטון", p.captionsEnabled) { b -> c.update { it.copy(captionsEnabled = b) } }

    // ---------------- style
    val st = c.editingStyle(p)
    val target = p.captions.firstOrNull { it.id == selectedId }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(if (target == null) "סגנון לכל הכתוביות" else "סגנון לשורה הנבחרת בלבד")
        Spacer(Modifier.weight(1f))
        if (target != null) TextButton(onClick = { c.selectedCaptionId.value = null }) { Text("חזרה לסגנון כללי") }
    }
    ChipRow(CaptionPreset.entries, st.preset, { it.label }) { pr ->
        c.updateStyle { old -> CaptionStyle.preset(pr).let { if (old.anchor == CaptionAnchor.FREE && pr != CaptionPreset.HEADLINE) it.copy(anchor = old.anchor, x = old.x, y = old.y) else it } }
    }
    Spacer(Modifier.height(6.dp))
    FontRow(st.fontId) { f -> c.updateStyle { it.copy(fontId = f) } }
    CommitSlider("גודל", st.sizeFraction, 0.022f..0.11f, { "${(it * 1000).roundToInt()}" }) { v -> c.updateStyle { it.copy(sizeFraction = v) } }
    Text("צבע טקסט", style = MaterialTheme.typography.labelMedium)
    ColorRow(st.textColor, { col -> c.updateStyle { it.copy(textColor = col) } })
    CommitSlider("שקיפות טקסט", st.textOpacity, 0.2f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.updateStyle { it.copy(textOpacity = v) } }
    SwitchRow("רקע מאחורי הטקסט", st.showBackground) { b -> c.updateStyle { it.copy(showBackground = b) } }
    if (st.showBackground) {
        ColorRow(st.backgroundColor, { col -> c.updateStyle { it.copy(backgroundColor = col or 0xFF000000.toInt()) } })
        CommitSlider("שקיפות רקע", st.backgroundOpacity, 0.1f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.updateStyle { it.copy(backgroundOpacity = v) } }
    }
    SwitchRow("הדגשת המילה המדוברת", st.highlightActiveWord) { b -> c.updateStyle { it.copy(highlightActiveWord = b) } }
    if (st.highlightActiveWord) {
        ChipRow(HighlightMode.entries, st.highlightMode, { it.label }) { m -> c.updateStyle { it.copy(highlightMode = m) } }
        Spacer(Modifier.height(4.dp))
        ColorRow(st.highlightColor, { col -> c.updateStyle { it.copy(highlightColor = col) } })
    }
    CommitSlider("קו מתאר", st.strokeWidth, 0f..0.3f, { if (it < 0.01f) "ללא" else "${(it * 100).roundToInt()}" }) { v -> c.updateStyle { it.copy(strokeWidth = v) } }
    CommitSlider("צל", st.shadow, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v -> c.updateStyle { it.copy(shadow = v) } }
    SwitchRow("צל רך מוסט (סגנון כותרת)", st.dropShadow) { b -> c.updateStyle { it.copy(dropShadow = b) } }
    Text("מילים בכל פעם", style = MaterialTheme.typography.labelMedium)
    ChipRow(listOf(0, 1, 2, 3), st.wordsPerChunk, { if (it == 0) "כל השורה" else "$it" }) { n -> c.updateStyle { it.copy(wordsPerChunk = n) } }
    SwitchRow("אנימציית כניסה קצרה", st.popIn) { b -> c.updateStyle { it.copy(popIn = b) } }
    CommitSlider("הטיה", st.tiltDeg, -12f..12f, { "${it.roundToInt()}°" }) { v -> c.updateStyle { it.copy(tiltDeg = v) } }
    Text("יישור", style = MaterialTheme.typography.labelMedium)
    ChipRow(CaptionAlign.entries, st.align, { it.label }) { a -> c.updateStyle { it.copy(align = a) } }
    Text("מיקום (או גררו את הכתובית בתצוגה)", style = MaterialTheme.typography.labelMedium)
    ChipRow(CaptionAnchor.entries, st.anchor, { it.label }) { a -> c.updateStyle { it.copy(anchor = a) } }
    Spacer(Modifier.height(6.dp))
    Button(onClick = c::applyStyleToAll, colors = ButtonDefaults.buttonColors(containerColor = Accent2, contentColor = Color.White)) { Text("החלת הסגנון על כל הכתוביות") }

    // ---------------- timing
    SectionTitle("סנכרון")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(-500L, -100L, 100L, 500L).forEach { d ->
            OutlinedButton(onClick = { c.shiftAllCaptions(d) }) { Text((if (d > 0) "+" else "−") + "%.1f".format(kotlin.math.abs(d) / 1000.0)) }
        }
    }
    Text("מזיז את כל הכתוביות קדימה או אחורה.", color = TextDim, style = MaterialTheme.typography.labelSmall)

    // ---------------- lines
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle("שורות (${p.captions.size}) – הקישו לעריכה")
        Spacer(Modifier.weight(1f))
        TextButton(onClick = c::addCaptionAtPlayhead) { Icon(Icons.Default.Add, null); Text("שורה חדשה") }
    }
    val currentSource = c.sourcePosition(position)
    p.captions.forEach { line ->
        val active = currentSource >= line.startMs && currentSource < line.endMs
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) Accent.copy(alpha = 0.25f) else Surface2)
                .clickable { c.mapper.sourceRangeToOutput(line.startMs, line.endMs).firstOrNull()?.let { c.seekTo(it.first) }; editing = line.id }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatTime(line.startMs), color = TextDim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(48.dp))
            Text(line.text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), modifier = Modifier.weight(1f))
            if (line.style != null) Text("סגנון משלה", color = Accent2, style = MaterialTheme.typography.labelSmall)
        }
    }
    editing?.let { id -> p.captions.firstOrNull { it.id == id }?.let { CaptionEditDialog(c, it, p.captions.lastOrNull()?.id == id) { editing = null } } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptionEditDialog(c: EditorController, line: CaptionLine, isLast: Boolean, onClose: () -> Unit) {
    var text by remember(line.id) { mutableStateOf(line.text) }
    val save = { if (text != line.text) c.setCaptionText(line.id, text) }
    AlertDialog(
        onDismissRequest = { save(); onClose() },
        title = { Text("עריכת כתובית • ${formatTime(line.startMs)}–${formatTime(line.endMs)}") },
        text = {
            Column {
                AppTextField(text, { text = it }, Modifier.fillMaxWidth())
                if (line.words.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("לחיצה על מילה קופצת אליה בסרטון", style = MaterialTheme.typography.labelSmall, color = TextDim)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        line.words.forEach { w ->
                            Column(
                                Modifier.clip(RoundedCornerShape(8.dp)).background(if (w.flag != null) Accent.copy(alpha = 0.35f) else Surface2)
                                    .clickable { c.seekToSource(w.startMs) }.padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(w.text, style = MaterialTheme.typography.bodyMedium)
                                Text("${formatTime(w.startMs)}", style = MaterialTheme.typography.labelSmall, color = TextDim)
                            }
                        }
                    }
                    line.words.firstOrNull { it.flag != null }?.let { Text("לבדיקה: \"${it.text}\" — ${it.flag}", style = MaterialTheme.typography.labelSmall, color = Accent) }
                }
                Spacer(Modifier.height(8.dp))
                Text("תזמון", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { c.shiftCaption(line.id, -100) }) { Text("כולה −0.1") }
                    TextButton(onClick = { c.shiftCaption(line.id, 100) }) { Text("כולה +0.1") }
                    TextButton(onClick = { c.setCaptionEdges(line.id, -100, 0) }) { Text("התחלה −0.1") }
                    TextButton(onClick = { c.setCaptionEdges(line.id, 0, 100) }) { Text("סוף +0.1") }
                    TextButton(onClick = { save(); c.resyncLine(line.id) }) { Text("סנכרון מחדש לאודיו") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { save(); c.splitCaption(line.id); onClose() }, enabled = text.trim().contains(' ')) { Text("פיצול") }
                    TextButton(onClick = { save(); c.mergeCaptionWithNext(line.id); onClose() }, enabled = !isLast) { Text("איחוד עם הבאה") }
                    TextButton(onClick = { save(); c.selectedCaptionId.value = line.id; onClose() }) { Text("סגנון לשורה זו") }
                    if (line.style != null) TextButton(onClick = { c.clearLineStyle(line.id); onClose() }) { Text("ביטול סגנון שורה") }
                    TextButton(onClick = { c.deleteCaption(line.id); onClose() }) { Text("מחיקה", color = Accent) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { save(); onClose() }) { Text("שמירה") } },
        dismissButton = { TextButton(onClick = onClose) { Text("ביטול") } },
    )
}


/** The caption on screen right now: retime it to the playhead or nudge it, reset its own position. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentCaptionCard(c: EditorController, p: Project, position: Long) {
    val dragAll by c.dragAllCaptions.collectAsState()
    val src = c.sourcePosition(position)
    val line = p.captions.firstOrNull { src >= it.startMs && src < it.endMs }
        ?: p.captions.minByOrNull { minOf(kotlin.math.abs(it.startMs - src), kotlin.math.abs(it.endMs - src)) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("גרירה מזיזה את כל הכתוביות", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Switch(dragAll, { c.dragAllCaptions.value = it })
        }
        if (line == null) return@Column
        val onScreen = src >= line.startMs && src < line.endMs
        Text(if (onScreen) "הכתובית שמוצגת עכשיו" else "הכתובית הקרובה", style = MaterialTheme.typography.labelMedium, color = TextDim)
        Text(line.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
        Text("${formatTime(line.startMs)} – ${formatTime(line.endMs)}", style = MaterialTheme.typography.bodySmall, color = TextDim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            TextButton(onClick = { c.captionStartHere(line.id) }) { Text("תתחיל כאן") }
            TextButton(onClick = { c.captionEndHere(line.id) }) { Text("תסתיים כאן") }
            TextButton(onClick = { c.shiftCaption(line.id, -100) }) { Text("הקדמה 0.1") }
            TextButton(onClick = { c.shiftCaption(line.id, 100) }) { Text("איחור 0.1") }
            TextButton(onClick = { c.setCaptionEdges(line.id, 0, -100) }) { Text("קיצור") }
            TextButton(onClick = { c.setCaptionEdges(line.id, 0, 100) }) { Text("הארכה") }
            if (line.posX != null) TextButton(onClick = { c.resetCaptionPosition(line.id) }) { Text("החזרה למיקום הרגיל") }
        }
    }
}


/** Personal dictionary: corrections learned from double-tap fixes, applied to each new transcription. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DictionaryCard() {
    val entries by il.reelcut.app.subtitles.PersonalDictionary.entries.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { il.reelcut.app.subtitles.PersonalDictionary.load() } }
    var open by remember { mutableStateOf(false) }
    if (entries.isEmpty()) return
    TextButton(onClick = { open = !open }) { Text("מילון אישי (${entries.size} תיקונים)" + if (open) " ▲" else " ▼") }
    if (open) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        entries.forEach { (wrong, right) ->
            Row(Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$wrong ← $right", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { il.reelcut.app.subtitles.PersonalDictionary.forget(wrong) }) { Text("✕", color = Accent) }
            }
        }
    }
}


/** One tap: cut "אממ", "אה"… out of the video and the captions. */
@Composable
private fun FillerCard(c: EditorController, p: Project) {
    var soft by remember { mutableStateOf(false) }
    val n = remember(p.captions, soft) { c.countFillers(soft) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("גם \"כאילו\", \"בעצם\", \"נגיד\"", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Switch(soft, { soft = it })
        }
        OutlinedButton(onClick = { c.removeFillers(soft) }, enabled = n > 0, modifier = Modifier.fillMaxWidth()) {
            Text(if (n > 0) "הסרת $n מילות מילוי מהסרטון" else "אין מילות מילוי")
        }
        Text("חותך את הקטעים מהווידאו ומהכתוביות. אפשר לבטל.", color = TextDim, style = MaterialTheme.typography.labelSmall)
    }
}


/** Words marked for checking after AI transcription: count + jump to the next one. */
@Composable
private fun ReviewCard(c: EditorController, p: Project) {
    val n = c.flaggedCount(p)
    val report by c.aiReport.collectAsState()
    if (n == 0 && report == null) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(10.dp)) {
        report?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextDim) }
        if (n > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$n מילים מסומנות לבדיקה", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Button(onClick = { c.nextFlagged() }, colors = ButtonDefaults.buttonColors(containerColor = Accent2, contentColor = Color.White)) { Text("למילה הבאה") }
        } else Text("אין מילים לבדיקה ✓", style = MaterialTheme.typography.titleSmall)
        if (n > 0) Text("לחיצה כפולה על המילה בתצוגה מתקנת אותה, והזמן שלה מחושב מחדש מהאודיו.", color = TextDim, style = MaterialTheme.typography.labelSmall)
    }
}

/** Optional Gemini key (the user's own), saved only on this device. */
@Composable
private fun GeminiKeyCard() {
    val repo = remember { il.reelcut.app.drafts.ProjectRepository() }
    var settings by remember { mutableStateOf(repo.settings()) }
    var key by remember { mutableStateOf(settings.geminiKey) }
    var open by remember { mutableStateOf(settings.geminiKey.isBlank()) }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (settings.geminiKey.isBlank()) "Gemini (אופציונלי): לא מוגדר" else "Gemini: מוגדר ✓", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { open = !open }) { Text(if (open) "סגירה" else "עריכה") }
        }
        if (open) {
            AppTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = "מפתח API של Gemini", singleLine = true)
            Text("מקבלים מפתח חינם ב-aistudio.google.com. המפתח נשמר רק במכשיר. בתוכנית החינמית גוגל עשויה להשתמש באודיו לשיפור המוצרים שלה. האודיו נשלח רק בתמלול AI.", color = TextDim, style = MaterialTheme.typography.labelSmall)
            Row {
                TextButton(onClick = { settings = settings.copy(geminiKey = key); repo.saveSettings(settings); open = false }) { Text("שמירה") }
                if (settings.geminiKey.isNotBlank()) TextButton(onClick = { key = ""; settings = settings.copy(geminiKey = ""); repo.saveSettings(settings) }) { Text("מחיקת המפתח", color = Accent) }
            }
        }
    }
}
