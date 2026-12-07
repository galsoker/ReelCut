package il.reelcut.app.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.ExportMath
import il.reelcut.app.model.Project
import il.reelcut.app.platform.ExportResolution
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.platform.ExportState
import il.reelcut.app.platform.ExportStatus
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.platform.Platform
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.Surface1
import il.reelcut.app.ui.theme.TextDim
import kotlin.math.roundToInt

@Composable
fun ExportDialog(c: EditorController, p: Project, onDismiss: () -> Unit) {
    val raw by ExportState.status.collectAsState()
    val status = raw.let { if ((it is ExportStatus.Done && it.projectId != p.id) || (it is ExportStatus.Failed && it.projectId != p.id)) ExportStatus.Idle else it }
    var resolution by rememberSaveable { mutableStateOf(if (minOf(p.videoWidth, p.videoHeight) > 1080) ExportResolution.P1080 else ExportResolution.ORIGINAL) }
    var cap30 by rememberSaveable { mutableStateOf(false) }
    var srt by rememberSaveable { mutableStateOf(false) }
    val hooks = remember { androidx.compose.runtime.mutableStateListOf(c.hookText(p) ?: "", "", "") }
    var variants by rememberSaveable { mutableStateOf(false) }
    val variant by c.variantProgress.collectAsState()
    val ask = LocalPlatformUi.current.rememberExportPermission {
        val s = ExportSettings(resolution, cap30, srt)
        if (variants) c.exportVariants(s, hooks) else c.export(s)
    }
    val desktop = Platform.services.isDesktop

    Dialog(onDismissRequest = { if (status !is ExportStatus.Running) { ExportState.reset(); onDismiss() } }) {
        Surface(shape = RoundedCornerShape(24.dp), color = Surface1, modifier = Modifier.widthIn(max = 520.dp)) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
                Text(if (desktop) "ייצוא לקובץ" else "ייצוא לגלריה", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                when (val s = status) {
                    is ExportStatus.Running -> {
                        variant?.let { (i, n) -> Text("גרסה $i מתוך $n", color = Accent, fontWeight = FontWeight.Bold) }
                        Text(s.stage, style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                        Text("${(s.progress * 100).roundToInt()}%" + if (desktop) "" else " • אפשר לצאת מהאפליקציה, הייצוא ממשיך ברקע", color = TextDim, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { if (variant != null) c.cancelVariants() else Platform.services.exporter.cancel() }) { Text("ביטול ייצוא", color = Accent) }
                    }
                    is ExportStatus.Done -> {
                        variant?.let { (i, n) -> Text("גרסה $i מתוך $n נשמרה, ממשיך לבאה…", color = Accent) }
                        Text("✓ נשמר: ${s.displayPath}", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { Platform.services.share(s.location) }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text(if (desktop) "הצגה בתיקייה" else "שיתוף") }
                            OutlinedButton(onClick = { Platform.services.openExternally(s.location) }) { Text("צפייה") }
                            TextButton(onClick = { ExportState.reset(); onDismiss() }) { Text("סגירה") }
                        }
                    }
                    is ExportStatus.Failed -> {
                        Text(s.message, color = Accent)
                        Text("נסו רזולוציה נמוכה יותר או 30fps.", color = TextDim, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { ExportState.reset() }) { Text("חזרה להגדרות") }
                    }
                    ExportStatus.Idle -> {
                        val (w, h) = ExportMath.outputSize(p, resolution.maxShortSide)
                        Text("רזולוציה", style = MaterialTheme.typography.titleSmall)
                        ChipRow(ExportResolution.entries, resolution, { it.label }) { resolution = it }
                        Text("$w×$h • ${p.frameRate.roundToInt()}fps במקור • ${formatTime(p.outputDurationMs)}", color = TextDim, style = MaterialTheme.typography.bodySmall)
                        if (p.frameRate > 31f) SwitchRow("הגבלה ל-30fps", cap30, "קובץ קטן יותר, ייצוא מהיר יותר") { cap30 = it }
                        if (p.captions.isNotEmpty()) SwitchRow("לשמור גם קובץ כתוביות .srt", srt, "להעלאה ל-YouTube / Meta עם כתוביות נפרדות") { srt = it }
                        SwitchRow("כמה גרסאות הוק (בדיקת A/B)", variants, "אותו סרטון עם טקסט פתיחה שונה, קובץ לכל גרסה") { variants = it }
                        if (variants) {
                            hooks.indices.forEach { i ->
                                AppTextField(hooks[i], { hooks[i] = it }, Modifier.fillMaxWidth().padding(top = 4.dp), label = "הוק ${i + 1}", singleLine = true)
                            }
                            Text(if (c.hookText(p) == null) "אין טקסט פתיחה בסרטון, יתווסף אחד ב-3 השניות הראשונות." else "מחליף את טקסט הפתיחה בכל גרסה.", color = TextDim, style = MaterialTheme.typography.labelSmall)
                        }
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = ask, modifier = Modifier.fillMaxWidth().height(56.dp), colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                            Text(if (variants) "ייצוא ${hooks.count { it.isNotBlank() }.coerceAtLeast(1)} גרסאות" else "ייצוא עכשיו", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("ללא סימן מים • H.264 + AAC • מתאים ל-TikTok, Instagram ו-YouTube", color = TextDim, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
