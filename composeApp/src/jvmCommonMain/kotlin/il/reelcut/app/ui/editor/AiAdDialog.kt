package il.reelcut.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import il.reelcut.app.audio.VoiceLibrary
import il.reelcut.app.engine.AdOptions
import il.reelcut.app.engine.EditorController
import il.reelcut.app.engine.adChecklist
import il.reelcut.app.engine.buildAiAd
import il.reelcut.app.engine.voiceFit
import il.reelcut.app.engine.UgcClip
import il.reelcut.app.engine.UgcOptions
import il.reelcut.app.engine.buildUgc
import il.reelcut.app.model.CaptionPreset
import il.reelcut.app.model.MusicCategory
import il.reelcut.app.music.MusicLibrary
import il.reelcut.app.music.MusicSynth
import il.reelcut.app.platform.LocalPlatformUi
import il.reelcut.app.ui.theme.Accent
import il.reelcut.app.ui.theme.AccentSoft
import il.reelcut.app.ui.theme.Ink
import il.reelcut.app.ui.theme.Line
import il.reelcut.app.ui.theme.Surface1
import il.reelcut.app.ui.theme.TextDim
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val Warn = Color(0xFFB45309)

/** "מודעת AI": choose a voiceover (with preview), captions and music, then one tap edits the whole ad. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiAdDialog(c: EditorController, onClose: () -> Unit) {
    val p by c.project.collectAsState()
    val project = p ?: return
    val voices by VoiceLibrary.entries.collectAsState()
    val previewPlaying by c.audioPreview.playing.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VoiceLibrary.load() } }

    var voiceId by remember { mutableStateOf<String?>(null) }
    var tighten by remember { mutableStateOf(true) }
    var mute by remember { mutableStateOf(true) }
    var trimVideo by remember { mutableStateOf(true) }
    var preset by remember { mutableStateOf(CaptionPreset.UGC_ENERGY) }
    var category by remember { mutableStateOf(MusicCategory.ENERGETIC) }
    var music by remember { mutableStateOf<MusicSynth.Spec?>(MusicLibrary.tracks.first()) }
    var musicVol by remember { mutableStateOf(0.1f) }
    var hook by remember { mutableStateOf("") }
    var cta by remember { mutableStateOf("לפרטים לחצו על הקישור") }
    var previewing by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var done by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(1) }   // 0 voiceover ad, 1 UGC auto-editor
    val bRolls = remember { androidx.compose.runtime.mutableStateListOf<UgcClip>() }
    var prompt by remember { mutableStateOf("") }
    var cutSilence by remember { mutableStateOf(true) }
    var cutFillers by remember { mutableStateOf(true) }
    var cutRetakes by remember { mutableStateOf(true) }
    var punchIn by remember { mutableStateOf(true) }
    var cleanVoice by remember { mutableStateOf(true) }

    LaunchedEffect(voices) { if (voiceId == null) voiceId = voices.lastOrNull()?.id }
    val voice = voices.firstOrNull { it.id == voiceId }
    val fit = voice?.let { c.voiceFit(it, tighten) }

    val pick = LocalPlatformUi.current.rememberFilePicker(listOf("audio/*", "video/*")) { f ->
        if (f != null) scope.launch {
            importing = true; error = null
            runCatching { VoiceLibrary.import(f) }.onSuccess { voiceId = it.id }.onFailure { error = "לא ניתן לקרוא את הקובץ: ${it.message}" }
            importing = false
        }
    }
    fun stopPreview() { c.audioPreview.stop(); previewing = null }
    val pickBRoll = LocalPlatformUi.current.rememberFilePicker(listOf("video/*")) { f -> if (f != null) bRolls.add(UgcClip(f, f.nameWithoutExtension)) }

    Dialog(onDismissRequest = { stopPreview(); onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.96f).heightIn(max = 760.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, null, tint = Accent)
                    Spacer(Modifier.width(8.dp))
                    Text("מודעת AI", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { stopPreview(); onClose() }) { Icon(Icons.Default.Close, "סגירה") }
                }
                Text("לחיצה אחת עורכת את כל הסרטון למודעה. כל פריט נשאר לעריכה בציר הזמן.", color = TextDim)
                if (stage == null && !done) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("UGC אוטומטי (מדבר למצלמה)", mode == 1) { mode = 1 }
                    Pill("וויסאובר על הסרטון", mode == 0) { mode = 0 }
                }

                if (stage != null || done) {
                    Spacer(Modifier.height(16.dp))
                    if (!done) {
                        Text(stage!!.first, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { stage!!.second }, Modifier.fillMaxWidth(), color = Accent)
                    } else {
                        Text("המודעה מוכנה ✓", style = MaterialTheme.typography.titleLarge, color = Accent)
                        Spacer(Modifier.height(8.dp))
                        adChecklist(c.project.value ?: project).forEach { (ok, t) -> CheckRow(ok, t) }
                        Spacer(Modifier.height(8.dp))
                        Text("אפשר לבטל הכול בלחיצה על ↶, ולשנות כל פריט בציר הזמן.", color = TextDim, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onClose, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("לצפייה במודעה") }
                    }
                    return@Column
                }

                if (mode == 1) {
                    Section("1 · B-Roll (צילומי מוצר, שימוש, תוצאות)")
                    Text("כל קטע יוצג 1.5–3 שניות מעל הדיבור, בלי לעצור את הקול. אפשר לכתוב מילה, והקטע יופיע כשהיא נאמרת.", color = TextDim, style = MaterialTheme.typography.bodySmall)
                    bRolls.forEachIndexed { i, b ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(Surface1).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(b.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                AppTextField(b.keyword, { bRolls[i] = b.copy(keyword = it) }, Modifier.fillMaxWidth(), label = "להציג כשנאמר (לא חובה)", singleLine = true)
                            }
                            IconButton(onClick = { bRolls.removeAt(i) }) { Icon(Icons.Default.Delete, "הסרה", tint = TextDim) }
                        }
                    }
                    OutlinedButton(onClick = pickBRoll, modifier = Modifier.padding(top = 4.dp)) { Text("+ הוספת B-Roll") }
                    Section("2 · חיתוך וקצב")
                    ToggleRow("חיתוך שתיקות (מעל 0.35 שנ')", cutSilence) { cutSilence = it }
                    ToggleRow("חיתוך \"אממ\", היסוסים וגמגומים", cutFillers) { cutFillers = it }
                    ToggleRow("חיתוך משפטים שהתחילו מחדש", cutRetakes) { cutRetakes = it }
                    ToggleRow("זום קפיצה (רחב ↔ קרוב כל 2.5–4 שנ')", punchIn) { punchIn = it }
                    ToggleRow("ניקוי רעשים מהקול (AI)", cleanVoice) { cleanVoice = it }
                    Section("הנחיות חופשיות (לא חובה)")
                    AppTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = "למשל: קצב מהיר / בלי מוזיקה / כתוביות למעלה / הוק: …", singleLine = false)
                }
                // ---------------- voiceover
                if (mode == 0) Section("1 · וויסאובר")
                if (mode == 0) {
                Choice(voiceId == null, "בלי וויסאובר (הקול המקורי של הסרטון)") { stopPreview(); voiceId = null }
                voices.forEach { v ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (voiceId == v.id) AccentSoft else Surface1).clickable { voiceId = v.id }.padding(end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(voiceId == v.id, { voiceId = v.id })
                        Column(Modifier.weight(1f)) {
                            Text(v.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            Text("${formatTime(v.durationMs)} • בלי שתיקות ${formatTime(v.tightMs)}", color = TextDim, style = MaterialTheme.typography.labelSmall)
                        }
                        val isPrev = previewing == v.id && previewPlaying
                        IconButton(onClick = { if (isPrev) stopPreview() else { previewing = v.id; c.audioPreview.play(VoiceLibrary.file(v)) } }) {
                            Icon(if (isPrev) Icons.Default.Stop else Icons.Default.PlayArrow, if (isPrev) "עצירה" else "השמעה", tint = Accent)
                        }
                        IconButton(onClick = { if (previewing == v.id) stopPreview(); VoiceLibrary.delete(v.id); if (voiceId == v.id) voiceId = null }) {
                            Icon(Icons.Default.Delete, "מחיקה מהספרייה", tint = TextDim)
                        }
                    }
                }
                OutlinedButton(onClick = pick, enabled = !importing, modifier = Modifier.padding(top = 4.dp)) { Text(if (importing) "מעלה…" else "+ העלאת וויסאובר לספרייה") }
                error?.let { Text(it, color = Warn, style = MaterialTheme.typography.bodySmall) }
                if (voice != null) {
                    ToggleRow("הסרת שתיקות ונשימות ארוכות", tighten) { tighten = it }
                    ToggleRow("השתקת הקול המקורי של הסרטון", mute) { mute = it }
                    fit?.let { f ->
                        Text("וויסאובר ${formatTime(f.voiceMs)} • סרטון ${formatTime(f.videoMs)}", color = TextDim, style = MaterialTheme.typography.bodySmall)
                        f.message?.let { msg ->
                            Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFFFF4E5)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, null, tint = Warn)
                                Spacer(Modifier.width(8.dp))
                                Text(msg, color = Warn, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (f.overMs < -2000) ToggleRow("לקצר את הסרטון לאורך הוויסאובר", trimVideo) { trimVideo = it }
                        if (f.overMs > 300 && !tighten) Text("טיפ: הסרת שתיקות תקצר אותו ל-${formatTime(voice.tightMs)}.", color = TextDim, style = MaterialTheme.typography.labelSmall)
                    }
                }

                }
                // ---------------- captions
                Section(if (mode == 1) "3 · סגנון כתוביות" else "2 · סגנון כתוביות")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CaptionPreset.entries.forEach { pr -> PresetCard(pr, pr == preset) { preset = pr } }
                }

                // ---------------- music
                Section(if (mode == 1) "4 · מוזיקת רקע (10% מהדיבור)" else "3 · מוזיקת רקע")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("בלי מוזיקה", music == null) { stopPreview(); music = null }
                    MusicCategory.entries.forEach { cat -> Pill(cat.label, category == cat && music != null) { category = cat; music = MusicLibrary.tracks.first { it.category == cat } } }
                }
                if (music != null) {
                    MusicLibrary.tracks.filter { it.category == category }.forEach { t ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp))
                                .background(if (music?.id == t.id) AccentSoft else Surface1).clickable { music = t },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(music?.id == t.id, { music = t })
                            Column(Modifier.weight(1f)) {
                                Text(t.title, style = MaterialTheme.typography.titleSmall)
                                Text("${t.bpm} BPM • רישיון חופשי (CC0)", color = TextDim, style = MaterialTheme.typography.labelSmall)
                            }
                            val isPrev = previewing == t.id && previewPlaying
                            IconButton(onClick = { if (isPrev) stopPreview() else { previewing = t.id; c.previewLibraryTrack(t) } }) {
                                Icon(if (isPrev) Icons.Default.Stop else Icons.Default.PlayArrow, if (isPrev) "עצירה" else "השמעה", tint = Accent)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("עוצמה ${(musicVol * 100).roundToInt()}% מהדיבור", Modifier.width(96.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(musicVol, { musicVol = it }, valueRange = 0f..2f, modifier = Modifier.weight(1f))
                    }
                }

                // ---------------- hook + CTA
                Section(if (mode == 1) "5 · הוק (רק אם תכתבו)" else "4 · הוק וקריאה לפעולה")
                AppTextField(hook, { hook = it }, Modifier.fillMaxWidth(), label = "הוק (ריק = בלי הוק)", singleLine = true)
                if (mode == 0) {
                    Spacer(Modifier.height(6.dp))
                    AppTextField(cta, { cta = it }, Modifier.fillMaxWidth(), label = "קריאה לפעולה (3 שניות אחרונות, עם אייקון קישור)", singleLine = true)
                }

                Section("מה ה-AI עושה כדי שהמודעה תמיר")
                (if (mode == 1) listOf(
                    "הדיבור מתחיל מהשנייה הראשונה, בלי פתיח ובלי הוק שלא כתבתם",
                    "שתיקות, \"אממ\", גמגומים ומשפטים שהתחילו מחדש נחתכים לקצב רציף",
                    "זום קפיצה בין רחב לקרוב בנקודות החיתוך, כמו ברפרנסים",
                    "B-Roll מעל הדיבור, אף פעם לא ב-2 השניות הראשונות",
                    "כתוביות לכל מילה עם מילת מפתח מודגשת, מוזיקה על 10%",
                ) else listOf(
                    "אין הוק אוטומטי: רק אם כתבתם אחד הוא מוצג ב-2.5 השניות הראשונות",
                    "כתוביות לכל מילה באמצע המסך, 2–3 מילים בכל פעם, עם הדגשת המילה המדוברת",
                    "וויסאובר בלי שתיקות, קול מקורי מושתק, מוזיקת רקע על 10% מעוצמת הדיבור",
                    "קריאה לפעולה עם אייקון קישור בסוף, בתוך האזור הבטוח",
                    "הסרטון מתקצר לאורך הוויסאובר, והסוף נעלם בהדרגה",
                )).forEach { CheckRow(true, it) }

                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        stopPreview()
                        scope.launch {
                            stage = "מתחיל…" to 0f
                            try {
                                if (mode == 1) c.buildUgc(UgcOptions(bRolls.toList(), preset, cutSilence, cutFillers = cutFillers, cutRetakes = cutRetakes, punchIn = punchIn, cleanVoice = cleanVoice,
                                    music = music, musicVolume = musicVol, hook = hook, prompt = prompt)) { s, f -> stage = s to f }
                                else c.buildAiAd(AdOptions(voice, tighten, mute, preset, music, musicVol, hook, cta, trimVideo)) { s, f -> stage = s to f }
                                done = true
                            } catch (e: Throwable) {
                                stage = null; error = "יצירת המודעה נכשלה: ${e.message ?: e::class.simpleName}"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                ) {
                    Icon(Icons.Default.AutoAwesome, null)
                    Spacer(Modifier.width(8.dp))
                    Text("יצירת המודעה", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(18.dp))
    Text(title, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Choice(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (selected) AccentSoft else Surface1).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick); Text(label)
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange)
    }
}

@Composable
private fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (selected) Ink else Surface1).border(1.dp, if (selected) Ink else Line, RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(label, color = if (selected) Color.White else Ink, style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun CheckRow(ok: Boolean, text: String) {
    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Icon(if (ok) Icons.Default.Check else Icons.Default.Close, null, tint = if (ok) Accent else Warn, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A small "phone" tile showing what the caption style looks like. */
@Composable
private fun PresetCard(pr: CaptionPreset, selected: Boolean, onClick: () -> Unit) {
    val shadow = Shadow(Color(0x99000000), androidx.compose.ui.geometry.Offset(2f, 3f), 6f)
    val sample: @Composable () -> Unit = when (pr) {
        CaptionPreset.CLASSIC -> { { Text("ככה עושים את זה", Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xA6000000)).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) } }
        CaptionPreset.BOLD_AD -> { { Text("ככה עושים", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, 0f), 8f))) } }
        CaptionPreset.KARAOKE -> { { Row { Text("ככה ", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = shadow)); Text("עושים", color = Color(0xFFFFD400), fontSize = 13.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = shadow)) } } }
        CaptionPreset.MINIMAL -> { { Text("ככה עושים את זה", color = Color.White, fontSize = 10.sp, style = TextStyle(shadow = shadow)) } }
        CaptionPreset.PUNCHY -> { { Text("ככה עושים!", Modifier.padding(2.dp), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(2f, 2f), 2f))) } }
        CaptionPreset.UGC_TALK -> { { Column(horizontalAlignment = Alignment.CenterHorizontally) { Row { Text("קריאטין ", color = Color(0xFFFF6FCF), fontSize = 10.sp, fontWeight = FontWeight.Bold, style = TextStyle(shadow = shadow)); Text("זה לא רק", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, style = TextStyle(shadow = shadow)) }; Text("לגברים", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, style = TextStyle(shadow = shadow)) } } }
        CaptionPreset.UGC_ENERGY -> { { Row(verticalAlignment = Alignment.Bottom) { Text("אל תהיו ", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, 0f), 6f))); Text("טיפשים", color = Color(0xFFFF3B30), fontSize = 16.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(0f, 0f), 6f))) } } }
        CaptionPreset.UGC_UNBOX -> { { Text("אנרגיה", color = Color(0xFFFFC21A), fontSize = 22.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = Shadow(Color.Black, androidx.compose.ui.geometry.Offset(1f, 2f), 4f))) } }
        CaptionPreset.HEADLINE -> { { Text("בעל\nעסק?", color = Color.White, fontSize = 22.sp, lineHeight = 22.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, style = TextStyle(shadow = shadow)) } }
    }
    Column(Modifier.width(96.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(96.dp, 132.dp).clip(RoundedCornerShape(14.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF8AB6D6), Color(0xFF3A5A78))))
                .border(if (selected) 3.dp else 1.dp, if (selected) Accent else Line, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) { sample() }
        Text(pr.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2)
    }
}
