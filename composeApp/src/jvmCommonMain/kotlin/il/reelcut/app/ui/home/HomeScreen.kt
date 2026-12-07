package il.reelcut.app.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import il.reelcut.app.drafts.DraftJanitor
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.model.Project
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.editor.formatTime
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Accent2
import il.reelcut.app.ui.theme.Green
import il.reelcut.app.ui.theme.Surface1
import il.reelcut.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(onOpen: (String) -> Unit) {
    val repo = remember { ProjectRepository() }
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var sizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var settings by remember { mutableStateOf(repo.settings()) }
    var importing by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var toDelete by remember { mutableStateOf<Project?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    suspend fun reload() {
        repo.runCleanup()
        projects = repo.list()
        sizes = withContext(Dispatchers.IO) { projects.associate { it.id to repo.sizeOf(it.id) } }
        settings = repo.settings()
    }
    LaunchedEffect(Unit) { reload() }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }

    val picker = LocalPlatformUi.current.rememberFilePicker(listOf("video/*")) { file ->
        if (file != null) scope.launch {
            importing = 0f
            try { val p = repo.create(file) { importing = it }; importing = null; onOpen(p.id) }
            catch (e: Exception) { importing = null; error = "לא הצלחנו לפתוח את הסרטון: ${e.message}" }
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(170.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("רילקאט", style = MaterialTheme.typography.displaySmall)
                Text("עורך סרטונים קצרים • כתוביות בעברית • חינם, בלי חשבון ובלי סימן מים", color = TextDim, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(20.dp))
                Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(24.dp)).background(Brush.linearGradient(listOf(Accent, Accent2)))) {
                    Button(
                        onClick = picker, enabled = importing == null, modifier = Modifier.fillMaxSize(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White), shape = RoundedCornerShape(24.dp),
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(36.dp)); Spacer(Modifier.size(8.dp))
                        Text("פרויקט חדש", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                if (projects.isEmpty() && importing == null) TextButton(onClick = {
                    scope.launch {
                        val demo = il.reelcut.app.platform.Platform.services.demoVideo()
                        if (demo == null) { error = "הסרטון לדוגמה לא נמצא בגרסה הזו"; return@launch }
                        importing = 0f
                        try { val p = repo.create(demo) { importing = it }; repo.save(p.copy(name = "פרויקט לדוגמה")); importing = null; onOpen(p.id) }
                        catch (e: Exception) { importing = null; error = "לא הצלחנו לפתוח את הדוגמה: ${e.message}" }
                    }
                }, modifier = Modifier.padding(top = 4.dp)) { Text("או נסו פרויקט לדוגמה (סרטון קצר עם דיבור בעברית)") }
                importing?.let {
                    Spacer(Modifier.height(12.dp)); Text("מעתיק את הסרטון לפרויקט…", color = TextDim)
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
                Spacer(Modifier.height(20.dp))
                // ---- storage card
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("ניקוי אוטומטי של טיוטות אחרי 48 שעות", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (settings.countFrom == DraftJanitor.CountFrom.LAST_EDIT) "נספר מהעריכה האחרונה • טיוטה נעולה לא נמחקת" else "נספר מיצירת הטיוטה • טיוטה נעולה לא נמחקת",
                                color = TextDim, style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Switch(settings.autoCleanup, onCheckedChange = { v -> settings = settings.copy(autoCleanup = v); repo.saveSettings(settings) })
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("בשימוש: ${DraftJanitor.formatBytes(sizes.values.sum())}", style = MaterialTheme.typography.labelMedium)
                        Text("נחסך עד היום: ${DraftJanitor.formatBytes(settings.freedBytesTotal)} (${settings.deletedCount} טיוטות)", color = Green, style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = {
                        settings = settings.copy(countFrom = if (settings.countFrom == DraftJanitor.CountFrom.LAST_EDIT) DraftJanitor.CountFrom.CREATION else DraftJanitor.CountFrom.LAST_EDIT)
                        repo.saveSettings(settings)
                    }) { Text(if (settings.countFrom == DraftJanitor.CountFrom.LAST_EDIT) "לספור מיצירת הטיוטה במקום" else "לספור מהעריכה האחרונה במקום") }
                }
                Spacer(Modifier.height(20.dp))
                Text(if (projects.isEmpty()) "עוד אין טיוטות. התחילו פרויקט חדש!" else "הטיוטות שלי", style = MaterialTheme.typography.titleMedium)
            }
        }
        items(projects, key = { it.id }) { p ->
            val thumb by produceState<ImageBitmap?>(null, p.id) { value = withContext(Dispatchers.IO) { repo.loadThumbnail(p.id) } }
            val remaining = DraftJanitor.remainingMs(repo.info(p).copy(sizeBytes = 0), now, settings.countFrom)
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Surface1).clickable { onOpen(p.id) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(9f / 12f).background(Color.Black), contentAlignment = Alignment.Center) {
                    val b = thumb
                    if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Icons.Default.Movie, null, tint = TextDim)
                    Text(
                        if (settings.autoCleanup) DraftJanitor.label(remaining) else "ניקוי כבוי",
                        style = MaterialTheme.typography.labelSmall, color = Color.White,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(50))
                            .background(if (p.locked) Accent2.copy(alpha = 0.9f) else if ((remaining ?: Long.MAX_VALUE) < 6 * 3_600_000) Accent.copy(alpha = 0.9f) else Color(0xAA000000))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Row(Modifier.padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text("${formatTime(p.outputDurationMs)} • ${DraftJanitor.formatBytes(sizes[p.id] ?: 0)}", color = TextDim, style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick = { scope.launch { repo.setLocked(p.id, !p.locked); projects = repo.list() } }) {
                        Icon(if (p.locked) Icons.Default.Lock else Icons.Default.LockOpen, if (p.locked) "ביטול נעילה" else "נעילה (לא יימחק)", tint = if (p.locked) Accent2 else TextDim)
                    }
                    IconButton(onClick = { toDelete = p }) { Icon(Icons.Default.Delete, "מחיקה", tint = TextDim) }
                }
            }
        }
    }

    toDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("למחוק את הטיוטה?") },
            text = { Text("\"${p.name}\" תימחק מהמכשיר. סרטונים שכבר ייצאתם לא יימחקו.") },
            confirmButton = { TextButton(onClick = { scope.launch { repo.delete(p.id); reload() }; toDelete = null }) { Text("מחיקה", color = Accent) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("ביטול") } },
        )
    }
    error?.let { msg -> AlertDialog(onDismissRequest = { error = null }, confirmButton = { TextButton(onClick = { error = null }) { Text("אישור") } }, text = { Text(msg) }) }
}
