package il.reelcut.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.TaskState
import il.reelcut.app.model.MusicCategory
import il.reelcut.app.model.Project
import il.reelcut.app.music.MusicLibrary
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Surface2
import il.reelcut.app.ui.theme.TextDim
import kotlin.math.roundToInt

@Composable
fun MusicPanel(c: EditorController, p: Project) {
    var category by rememberSaveable { mutableStateOf(MusicCategory.ENERGETIC) }
    var previewing by remember { mutableStateOf<String?>(null) }
    val playing by c.audioPreview.playing.collectAsState()
    val task by c.audioTask.collectAsState()
    val pick = LocalPlatformUi.current.rememberFilePicker(listOf("audio/*")) { f -> if (f != null) c.importMusic(f) }

    p.music?.let { m ->
        Text("ברקע: ${m.title}", style = MaterialTheme.typography.titleSmall)
        var trim by remember(m.fileName, m.startInTrackMs, m.endInTrackMs) { mutableStateOf(m.startInTrackMs.toFloat()..(m.endInTrackMs ?: m.trackDurationMs).toFloat()) }
        Text("חיתוך: ${formatTime(trim.start.toLong())} – ${formatTime(trim.endInclusive.toLong())}", color = TextDim, style = MaterialTheme.typography.labelMedium)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            RangeSlider(value = trim, onValueChange = { r -> if (r.endInclusive - r.start > 1000f) trim = r },
                onValueChangeFinished = { c.updateMusic { it.copy(startInTrackMs = trim.start.toLong(), endInTrackMs = trim.endInclusive.toLong()) } },
                valueRange = 0f..m.trackDurationMs.toFloat().coerceAtLeast(1f))
        }
        SwitchRow("לופ אוטומטי לכל אורך הסרטון", m.loop) { b -> c.updateMusic { it.copy(loop = b) } }
        CommitSlider("עוצמת מוזיקה (עד פי 2)", m.volume, 0f..2f, { "${(it * 100).roundToInt()}%" }) { v -> c.updateMusic { it.copy(volume = v) } }
        SwitchRow("איזון אוטומטי (Ducking)", m.autoDuck, "המוזיקה יורדת כשמישהו מדבר: וייסאובר או דיבור בסרטון") { b -> c.updateMusic { it.copy(autoDuck = b) } }
        if (m.autoDuck) CommitSlider("עוצמה בזמן דיבור", m.duckLevel, 0.05f..0.8f, { "${(it * 100).roundToInt()}%" }) { v -> c.updateMusic { it.copy(duckLevel = v) } }
        CommitSlider("דהייה בסוף", m.fadeOutMs.toFloat(), 0f..4000f, { "%.1f שנ'".format(it / 1000f) }) { v -> c.updateMusic { it.copy(fadeOutMs = v.toLong()) } }
        TextButton(onClick = c::removeMusic) { Icon(Icons.Default.Delete, null); Text("הסרת המוזיקה") }
    }

    SectionTitle("ספריית מוזיקה חינמית")
    Text("10 רצועות מקוריות שהאפליקציה מלחינה ומפיקה בעצמה. רישיון CC0: בלי תמלוגים, בלי קרדיט ובלי סטרייקים. מתאים ל-UGC ולמודעות Meta/TikTok.", color = TextDim, style = MaterialTheme.typography.labelSmall)
    Spacer(Modifier.height(6.dp))
    ChipRow(MusicCategory.entries, category, { it.label }) { category = it }
    if (task is TaskState.Running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    MusicLibrary.tracks.filter { it.category == category }.forEach { spec ->
        val inUse = p.music?.libraryId == spec.id
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(if (inUse) Accent.copy(alpha = 0.22f) else Surface2).padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isPrev = previewing == spec.id && playing
            IconButton(onClick = { if (isPrev) { c.stopPreview(); previewing = null } else { previewing = spec.id; c.previewLibraryTrack(spec) } }) {
                Icon(if (isPrev) Icons.Default.Stop else Icons.Default.PlayArrow, if (isPrev) "עצירה" else "האזנה")
            }
            Column(Modifier.weight(1f)) {
                Text(spec.title, style = MaterialTheme.typography.bodyMedium)
                Text("${spec.bpm} BPM • לופ ${formatTime(spec.durationMs)}", color = TextDim, style = MaterialTheme.typography.labelSmall)
            }
            if (inUse) Icon(Icons.Default.Check, "בשימוש", tint = Accent)
            else TextButton(onClick = { c.useLibraryTrack(spec) }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("הוספה") }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = pick) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("מוזיקה משלכם מהמכשיר") }
    Text("בקובץ משלכם, וודאו שיש לכם רישיון שימוש.", color = TextDim, style = MaterialTheme.typography.labelSmall)
}
