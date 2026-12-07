package il.reelcut.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FilterVintage
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.EditorTab
import il.reelcut.app.model.Project
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.platform.Platform
import il.reelcut.app.ui.AppModels
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Surface1
import il.reelcut.app.ui.theme.TextDim

fun tabIcon(t: EditorTab): ImageVector = when (t) {
    EditorTab.EDIT -> Icons.Default.ContentCut
    EditorTab.CAPTIONS -> Icons.Default.ClosedCaption
    EditorTab.TEXT -> Icons.Default.TextFields
    EditorTab.VOICE -> Icons.Default.Mic
    EditorTab.MUSIC -> Icons.Default.MusicNote
    EditorTab.FILTERS -> Icons.Default.FilterVintage
}

@Composable
fun EditorScreen(projectId: String, onBack: () -> Unit) {
    val c = remember(projectId) { EditorController.obtain(projectId, AppModels.manager) }
    val close = { c.saveNow(); EditorController.release(projectId); onBack() }
    LocalPlatformUi.current.BackHandler { close() }
    DisposableEffect(projectId) {
        setOpenProject(projectId)
        onDispose { setOpenProject(null) }
    }
    val project by c.project.collectAsState()
    val p = project ?: run { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    val position by c.position.collectAsState()
    val tab by c.tab.collectAsState()
    val message by c.message.collectAsState()
    var showExport by remember { mutableStateOf(false) }
    var showKeys by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); c.consumeMessage() } }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    BoxWithConstraints(
        Modifier.fillMaxSize().focusRequester(focus).focusable()
            .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown) handleKey(c, e, onExport = { showExport = true }, onClose = close) else false }
    ) {
        val wide = maxWidth >= 1000.dp
        if (wide) WideLayout(c, p, position, tab, onBack = close, onExport = { showExport = true }, onKeys = { showKeys = true })
        else CompactLayout(c, p, position, tab, onBack = close, onExport = { showExport = true })
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 90.dp))
    }
    val aiAd by c.showAiAd.collectAsState()
    if (aiAd) AiAdDialog(c) { c.showAiAd.value = false }
    if (showExport) ExportDialog(c, p, onDismiss = { showExport = false; runCatching { focus.requestFocus() } })
    if (showKeys) ShortcutsDialog { showKeys = false }
    EditorTour()
}

/** The 48-hour cleanup never deletes the draft that is open right now. */
private fun setOpenProject(id: String?) { il.reelcut.app.drafts.OpenProject.id = id }

/** Desktop & hardware-keyboard shortcuts. Returns true when the key was used. */
private fun handleKey(c: EditorController, e: androidx.compose.ui.input.key.KeyEvent, onExport: () -> Unit, onClose: () -> Unit): Boolean {
    val mod = e.isCtrlPressed || e.isMetaPressed
    if (mod) return when (e.key) {
        Key.Z -> { if (e.isShiftPressed) c.redo() else c.undo(); true }
        Key.Y -> { c.redo(); true }
        Key.E -> { onExport(); true }
        Key.S -> { c.saveNow(); c.say("נשמר"); true }
        Key.B -> { c.splitAtPlayhead(); true }
        Key.One -> { c.tab.value = EditorTab.EDIT; true }
        Key.Two -> { c.tab.value = EditorTab.CAPTIONS; true }
        Key.Three -> { c.tab.value = EditorTab.TEXT; true }
        Key.Four -> { c.tab.value = EditorTab.VOICE; true }
        Key.Five -> { c.tab.value = EditorTab.MUSIC; true }
        Key.Six -> { c.tab.value = EditorTab.FILTERS; true }
        else -> false
    }
    if (Typing.active > 0) return false // typing in a text field
    val step = if (e.isShiftPressed) 1000L else 100L
    return when (e.key) {
        Key.Spacebar -> { c.togglePlay(); true }
        Key.DirectionRight -> { c.nudge(step); true }   // time runs left → right on the timeline
        Key.DirectionLeft -> { c.nudge(-step); true }
        Key.MoveHome -> { c.seekTo(0); true }
        Key.MoveEnd -> { c.project.value?.let { c.seekTo(it.outputDurationMs - 1) }; true }
        Key.S -> { c.splitAtPlayhead(); true }
        Key.Delete, Key.Backspace -> { c.deleteSelection(); true }
        Key.Escape -> { if (c.selectedLayerId.value != null || c.selectedCaptionId.value != null) { c.selectedLayerId.value = null; c.selectedCaptionId.value = null } else onClose(); true }
        else -> false
    }
}

@Composable
private fun TopBar(c: EditorController, onBack: () -> Unit, onExport: () -> Unit, onKeys: (() -> Unit)? = null) {
    val canUndo by c.canUndo.collectAsState()
    val canRedo by c.canRedo.collectAsState()
    val safe by c.showSafeZones.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזרה") }
        IconButton(onClick = c::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "ביטול פעולה (Ctrl+Z)") }
        IconButton(onClick = c::redo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "חזרה על פעולה (Ctrl+Y)") }
        if (onKeys != null) IconButton(onClick = { c.showSafeZones.value = !safe }) { Icon(if (safe) Icons.Default.GridOn else Icons.Default.GridOff, "אזורים בטוחים", tint = if (safe) Accent else TextDim) }
        if (onKeys != null) IconButton(onClick = onKeys) { Icon(Icons.Default.Keyboard, "קיצורי מקלדת", tint = TextDim) }
        Spacer(Modifier.weight(1f))
        Button(onClick = { c.showAiAd.value = true }, colors = ButtonDefaults.buttonColors(containerColor = il.reelcut.app.ui.theme.Accent2, contentColor = Color.White), shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text("מודעת AI", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Spacer(Modifier.width(6.dp))
        Button(onClick = onExport, colors = ButtonDefaults.buttonColors(containerColor = Accent), shape = RoundedCornerShape(50), contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text("ייצוא", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
        }
    }
}

@Composable
private fun Transport(c: EditorController, p: Project, position: Long) {
    val playing by c.playing.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledIconButton(onClick = c::togglePlay, modifier = Modifier.size(52.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = il.reelcut.app.ui.theme.Ink, contentColor = Color.White)) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "השהיה (רווח)" else "ניגון (רווח)", Modifier.size(30.dp))
        }
        Spacer(Modifier.width(12.dp))
        // Times are left-to-right ("0:01.3 / 0:26.8"), even inside the Hebrew UI.
        Text("${formatTime(position)} / ${formatTime(p.outputDurationMs)}", style = MaterialTheme.typography.titleMedium.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), color = Color.White)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = c::splitAtPlayhead) { Icon(Icons.Default.ContentCut, "פיצול במיקום הנוכחי (S)") }
    }
}

@Composable
private fun Panel(c: EditorController, p: Project, position: Long, tab: EditorTab) {
    when (tab) {
        EditorTab.EDIT -> EditPanel(c, p)
        EditorTab.CAPTIONS -> CaptionsPanel(c, p)
        EditorTab.TEXT -> TextPanel(c, p, position)
        EditorTab.VOICE -> VoicePanel(c, p)
        EditorTab.MUSIC -> MusicPanel(c, p)
        EditorTab.FILTERS -> FiltersPanel(c, p)
    }
}

/** Phone: preview on top, tools below, tabs at the bottom. */
@Composable
private fun CompactLayout(c: EditorController, p: Project, position: Long, tab: EditorTab, onBack: () -> Unit, onExport: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar(c, onBack, onExport)
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { VideoPreview(c, p, position) }
        Transport(c, p, position)
        MultiTrackTimeline(c, p, position, height = 176.dp)
        TimelineActions(c, p)
        Column(Modifier.fillMaxWidth().weight(0.8f, fill = true).heightIn(max = 230.dp).background(Surface1).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Panel(c, p, position, tab)
        }
        NavigationBar(containerColor = il.reelcut.app.ui.theme.Surface1, tonalElevation = 0.dp) {
            EditorTab.entries.forEach { t ->
                NavigationBarItem(
                    selected = t == tab, onClick = { c.tab.value = t },
                    icon = { Icon(tabIcon(t), null) }, label = { Text(t.label, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = il.reelcut.app.ui.theme.Ink, indicatorColor = Accent, selectedTextColor = Accent),
                )
            }
        }
    }
}

/** Desktop / tablet: tool rail + panel on the right (RTL start), big preview, wide timeline. */
@Composable
private fun WideLayout(c: EditorController, p: Project, position: Long, tab: EditorTab, onBack: () -> Unit, onExport: () -> Unit, onKeys: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar(c, onBack, onExport, onKeys)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            NavigationRail(containerColor = il.reelcut.app.ui.theme.Surface1) {
                EditorTab.entries.forEachIndexed { i, t ->
                    NavigationRailItem(
                        selected = t == tab, onClick = { c.tab.value = t },
                        icon = { Icon(tabIcon(t), "${t.label} (Ctrl+${i + 1})") }, label = { Text(t.label) },
                        colors = NavigationRailItemDefaults.colors(selectedIconColor = il.reelcut.app.ui.theme.Ink, indicatorColor = Accent, selectedTextColor = Accent),
                    )
                }
            }
            Column(Modifier.width(400.dp).fillMaxHeight().background(Surface1).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp)) {
                Panel(c, p, position, tab)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { VideoPreview(c, p, position) }
                Transport(c, p, position)
                MultiTrackTimeline(c, p, position, height = 220.dp)
                TimelineActions(c, p)
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun ShortcutsDialog(onDismiss: () -> Unit) {
    val rows = listOf(
        "רווח" to "ניגון / השהיה", "← →" to "קפיצה של 0.1 שנ' (עם Shift: שנייה)", "Home / End" to "התחלה / סוף",
        "S  או  Ctrl+B" to "פיצול במיקום הנוכחי", "Delete" to "מחיקת השכבה או הקטע הנבחר", "Ctrl+Z / Ctrl+Y" to "ביטול / חזרה",
        "Ctrl+E" to "ייצוא", "Ctrl+S" to "שמירה", "Ctrl+1…6" to "מעבר בין הלשוניות", "Esc" to "ביטול בחירה / יציאה",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("קיצורי מקלדת") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { (k, v) ->
                    Row { Text(k, fontWeight = FontWeight.Bold, modifier = Modifier.width(140.dp)); Text(v, color = TextDim) }
                }
                Text("ב-Mac אפשר להשתמש ב-⌘ במקום Ctrl.", color = TextDim, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("סגירה") } },
    )
}


/** First time in the editor: three short steps, then never again. */
@Composable
private fun EditorTour() {
    val repo = remember { il.reelcut.app.drafts.ProjectRepository() }
    var step by remember { mutableStateOf(if (runCatching { repo.settings().tourDone }.getOrDefault(true)) -1 else 0) }
    if (step < 0) return
    val steps = listOf(
        "1 · כתוביות בלחיצה" to "בלשונית \"כתוביות\" לוחצים \"יצירת כתוביות\". התמלול רץ בטלפון, בלי אינטרנט, תוך שניות.",
        "2 · מתקנים ומזיזים" to "לחיצה כפולה על מילה מתקנת אותה, והאפליקציה זוכרת את התיקון לפעם הבאה. גרירה מזיזה את הכתובית שעל המסך, ו\"תתחיל כאן / תסתיים כאן\" מתזמנים אותה.",
        "3 · מייצאים" to "בלי סימן מים. אפשר לייצא כמה גרסאות עם הוק שונה לבדיקת A/B, ולהסיר \"אממ\" ו\"אה\" בלחיצה.",
    )
    val finish = { step = -1; runCatching { repo.saveSettings(repo.settings().copy(tourDone = true)) } }
    AlertDialog(
        onDismissRequest = { finish() },
        title = { Text(steps[step].first) },
        text = { Text(steps[step].second) },
        confirmButton = { TextButton(onClick = { if (step < steps.lastIndex) step++ else finish() }) { Text(if (step < steps.lastIndex) "הבא" else "יאללה, מתחילים") } },
        dismissButton = { TextButton(onClick = { finish() }) { Text("דילוג") } },
    )
}
