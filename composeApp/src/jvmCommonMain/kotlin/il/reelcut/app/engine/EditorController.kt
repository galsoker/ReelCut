package il.reelcut.app.engine

import androidx.compose.ui.graphics.ImageBitmap
import il.reelcut.app.audio.AudioMixer
import il.reelcut.app.audio.Denoiser
import il.reelcut.app.audio.SilenceRemover
import il.reelcut.app.drafts.ProjectRepository
import il.reelcut.app.media.WavIO
import il.reelcut.app.model.CaptionLine
import il.reelcut.app.model.CaptionStyle
import il.reelcut.app.model.CaptionWord
import il.reelcut.app.model.MusicTrack
import il.reelcut.app.model.Project
import il.reelcut.app.model.Segment
import il.reelcut.app.model.TextLayer
import il.reelcut.app.model.VoiceClip
import il.reelcut.app.music.MusicLibrary
import il.reelcut.app.music.MusicSynth
import il.reelcut.app.platform.ExportSettings
import il.reelcut.app.platform.Platform
import il.reelcut.app.platform.PreviewPlayer
import il.reelcut.app.subtitles.SubtitleIO
import il.reelcut.app.whisper.ModelManager
import il.reelcut.app.whisper.SpeechLanguage
import il.reelcut.app.whisper.Transcriber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class EditorTab(val label: String) {
    EDIT("עריכה"), CAPTIONS("כתוביות"), TEXT("טקסט"), VOICE("קול"), MUSIC("מוזיקה"), FILTERS("פילטרים")
}

sealed interface TaskState {
    data object Idle : TaskState
    data class Running(val stage: String, val progress: Float) : TaskState
    data class Error(val message: String) : TaskState
}

sealed interface RecordState {
    data object Idle : RecordState
    data class Countdown(val n: Int) : RecordState
    data class Recording(val elapsedMs: Long, val level: Float) : RecordState
    data class Processing(val stage: String) : RecordState
}

/**
 * All editor logic, shared by Android and desktop: project state, undo/redo, autosave, playback sync,
 * cuts, captions (transcribe, edit, styles, SRT/VTT), text layers, voiceover (record, denoise, dead-air
 * removal), music and export.
 */
class EditorController(val projectId: String, val models: ModelManager) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    internal val repo = ProjectRepository()
    val player: PreviewPlayer = Platform.services.createPlayer()
    val audioPreview = Platform.services.createAudioPreview()

    private val _project = MutableStateFlow<Project?>(null)
    val project: StateFlow<Project?> = _project.asStateFlow()
    val position: StateFlow<Long> get() = player.positionMs
    val playing: StateFlow<Boolean> get() = player.playing

    val tab = MutableStateFlow(EditorTab.EDIT)
    val selectedSegment = MutableStateFlow(0)
    val selectedLayerId = MutableStateFlow<String?>(null)
    /** Caption line whose style is being edited on its own (null = global style). */
    val selectedCaptionId = MutableStateFlow<String?>(null)
    val showSafeZones = MutableStateFlow(true)
    val denoiseVoice = MutableStateFlow(true)
    /** Fixed, automatic dead-air settings: silences > 0.35 s and heavy breaths go, 0.1 s of air stays. */
    val silenceSettings = MutableStateFlow(SilenceRemover.Settings(minSilenceMs = 350, keepPaddingMs = 100, sensitivityDb = 10f, removeBreaths = true))

    private val _transcription = MutableStateFlow<TaskState>(TaskState.Idle)
    val transcription: StateFlow<TaskState> = _transcription.asStateFlow()
    private val _record = MutableStateFlow<RecordState>(RecordState.Idle)
    val record: StateFlow<RecordState> = _record.asStateFlow()
    private val _audioTask = MutableStateFlow<TaskState>(TaskState.Idle)
    val audioTask: StateFlow<TaskState> = _audioTask.asStateFlow()
    private val _thumbs = MutableStateFlow<List<ImageBitmap>>(emptyList())
    val thumbs: StateFlow<List<ImageBitmap>> = _thumbs.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private val _canUndo = MutableStateFlow(false); val canUndo: StateFlow<Boolean> = _canUndo
    private val _canRedo = MutableStateFlow(false); val canRedo: StateFlow<Boolean> = _canRedo

    var mapper = TimeMapper(emptyList()); private set
    private var voiceSpeech: List<LongRange> = emptyList()
    private var saveJob: Job? = null
    private var mixJob: Job? = null
    private var transcribeJob: Job? = null
    private var recordJob: Job? = null
    private var recorder: il.reelcut.app.platform.VoiceRecorderService? = null
    private var recordStartMs = 0L

    val projectDir: File get() = repo.projectDir(projectId)

    init {
        player.setOnEnded { player.pause(); recorder?.stop() }
        scope.launch {
            val p = repo.load(projectId) ?: return@launch
            _project.value = p
            mapper = TimeMapper(p.segments)
            prepareCutFrames(p)
            player.load(repo.videoFile(p), p.segments, 0)
            player.setFilters(p.filters)
            remix(p)
            _thumbs.value = withContext(Dispatchers.IO) { runCatching { Platform.services.media.thumbnails(repo.videoFile(p), p.sourceDurationMs, 14, 120) }.getOrDefault(emptyList()) }
        }
        scope.launch { tick() }
        // Prepare the built-in fast model in the background (first run copies it out of the APK, ~1 s).
        scope.launch { if (models.builtIn.value == null) models.setBuiltIn(runCatching { Platform.services.fastModelDir() }.getOrNull()) }
    }

    // ------------------------------------------------------------------ state, undo, autosave

    fun update(recordUndo: Boolean = true, transform: (Project) -> Project) {
        val old = _project.value ?: return
        val new = transform(old)
        if (new == old) return
        if (recordUndo) { undoStack.addLast(old); if (undoStack.size > 80) undoStack.removeFirst(); redoStack.clear() }
        apply(old, new)
    }

    private fun apply(old: Project, new: Project) {
        _project.value = new
        _canUndo.value = undoStack.isNotEmpty(); _canRedo.value = redoStack.isNotEmpty()
        if (old.segments != new.segments) {
            mapper = TimeMapper(new.segments)
            player.load(repo.videoFile(new), new.segments, position.value.coerceAtMost((new.outputDurationMs - 1).coerceAtLeast(0)))
        }
        if (old.segments != new.segments || old.motion != new.motion) prepareCutFrames(new)
        if (old.filters != new.filters) player.setFilters(new.filters)
        if (old.voiceClips != new.voiceClips || old.segments != new.segments || old.music != new.music || old.extraMusic != new.extraMusic || old.cleanedAudio != new.cleanedAudio ||
            (old.captions.isEmpty() != new.captions.isEmpty())) remix(new)
        scheduleSave()
    }

    private var cutFramesJob: kotlinx.coroutines.Job? = null
    private fun prepareCutFrames(p: Project) {
        cutFramesJob?.cancel()
        cutFramesJob = scope.launch(Dispatchers.IO) { kotlinx.coroutines.delay(600); il.reelcut.app.render.CutFrames.prepare(p) }
    }

    fun checkpoint() {
        val cur = _project.value ?: return
        undoStack.addLast(cur); if (undoStack.size > 80) undoStack.removeFirst(); redoStack.clear()
        _canUndo.value = true; _canRedo.value = false
    }

    fun undo() { val cur = _project.value ?: return; val prev = undoStack.removeLastOrNull() ?: return; redoStack.addLast(cur); apply(cur, prev) }
    fun redo() { val cur = _project.value ?: return; val next = redoStack.removeLastOrNull() ?: return; undoStack.addLast(cur); apply(cur, next) }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch { delay(600); _project.value?.let { repo.save(it) } }
    }

    fun saveNow() { _project.value?.let { p -> scope.launch { repo.save(p) } } }
    fun say(msg: String) { _message.value = msg }
    fun consumeMessage() { _message.value = null }

    // ------------------------------------------------------------------ playback

    private suspend fun tick() {
        while (scope.isActive) {
            val p = _project.value
            if (p != null && player.playing.value) {
                val pos = position.value
                val recording = _record.value is RecordState.Recording
                player.setOriginalVolume(if (recording) 0f else AudioMixer.originalGain(p, voiceSpeech, pos).coerceIn(0f, 1f))
                player.setBackgroundVolume(if (recording) 0f else 1f)
                val rec = _record.value
                if (rec is RecordState.Recording) _record.value = rec.copy(elapsedMs = pos - recordStartMs, level = recorder?.level ?: 0f)
            }
            delay(16)
        }
    }

    fun togglePlay() {
        if (player.playing.value) player.pause() else {
            val p = _project.value ?: return
            if (position.value >= p.outputDurationMs - 50) seekTo(0)
            player.play()
        }
    }

    fun seekTo(outputMs: Long) {
        val p = _project.value ?: return
        val t = outputMs.coerceIn(0, p.outputDurationMs)
        player.seekTo(t)
        player.setOriginalVolume(AudioMixer.originalGain(p, voiceSpeech, t).coerceIn(0f, 1f))
    }

    fun nudge(deltaMs: Long) = seekTo(position.value + deltaMs)
    fun sourcePosition(outputMs: Long = position.value) = mapper.outputToSource(outputMs)

    // ------------------------------------------------------------------ cut / trim

    fun splitAtPlayhead() {
        val p = _project.value ?: return
        val (i, pos) = mapper.locate(position.value)
        val seg = p.segments.getOrNull(i) ?: return
        val cut = seg.sourceStartMs + pos
        if (cut - seg.sourceStartMs < 200 || seg.sourceEndMs - cut < 200) { say("קרוב מדי לקצה הקטע"); return }
        update { it.copy(segments = it.segments.toMutableList().apply { set(i, seg.copy(sourceEndMs = cut)); add(i + 1, Segment(sourceStartMs = cut, sourceEndMs = seg.sourceEndMs)) }) }
        selectedSegment.value = i + 1
    }

    fun deleteSegment(i: Int = selectedSegment.value) {
        val p = _project.value ?: return
        if (p.segments.size <= 1) { say("חייב להישאר לפחות קטע אחד"); return }
        update { it.copy(segments = it.segments.filterIndexed { k, _ -> k != i }) }
        selectedSegment.value = (i - 1).coerceAtLeast(0)
    }

    fun setSegmentRange(i: Int, startMs: Long, endMs: Long) = update { p ->
        val seg = p.segments.getOrNull(i) ?: return@update p
        val s = startMs.coerceIn(0, p.sourceDurationMs - 300)
        val e = endMs.coerceIn(s + 300, p.sourceDurationMs)
        p.copy(segments = p.segments.toMutableList().apply { set(i, seg.copy(sourceStartMs = s, sourceEndMs = e)) })
    }

    /** Delete key: selected text layer, else selected clip. */
    fun deleteSelection() {
        if (timelineSel.value != null) { deleteSelected(); return }
        val id = selectedLayerId.value
        if (id != null) deleteLayer(id) else deleteSegment()
    }

    // ------------------------------------------------------------------ captions

    private val _transcribeSeconds = MutableStateFlow(0)
    /** Seconds since transcription started (the UI shows it so the user sees it's working). */
    val transcribeSeconds: StateFlow<Int> = _transcribeSeconds.asStateFlow()

    /**
     * @param accurate false = FAST built-in model (Ozen-v1, seconds), true = big ivrit.ai Turbo (minutes on a phone).
     */
    fun transcribe(language: SpeechLanguage, accurate: Boolean) {
        val p = _project.value ?: return
        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            val builtIn = models.builtIn.value ?: runCatching { Platform.services.fastModelDir() }.getOrNull().also { models.setBuiltIn(it) }
            val big = models.readyModel()?.first
            val (model, fast) = when {
                accurate && big != null -> big to false
                accurate -> { say("למצב 'דיוק מרבי' צריך קודם להוריד את המודל הגדול"); return@launch }
                builtIn != null -> builtIn to true
                big != null -> big to false
                else -> { say("אין מודל תמלול בגרסה הזו. הורידו את המודל."); return@launch }
            }
            _transcription.value = TaskState.Running("מתחיל…", 0f)
            _transcribeSeconds.value = 0
            val ticker = launch { while (true) { delay(1000); _transcribeSeconds.value++ } }
            try {
                val onProg: (String, Float) -> Unit = { stage, prog -> _transcription.value = TaskState.Running(stage, prog) }
                val raw = if (fast) Transcriber.transcribeFast(repo.videoFile(p), model, onProg)
                else Transcriber.transcribe(repo.videoFile(p), model, language, false, onProg)
                val (lines, fixes) = il.reelcut.app.subtitles.PersonalDictionary.apply(raw)
                update { it.copy(captions = lines, captionsEnabled = true) }
                _transcription.value = TaskState.Idle
                say(if (lines.isEmpty()) "לא זוהה דיבור בסרטון" else "נוצרו ${lines.size} שורות תוך ${_transcribeSeconds.value} שנ'" + (if (fixes > 0) " • $fixes תיקונים מהמילון האישי" else "") + ". לחיצה כפולה על מילה מתקנת אותה.")
            } catch (e: CancellationException) { throw e
            } catch (e: OutOfMemoryError) { Transcriber.release(); _transcription.value = TaskState.Error("אין מספיק זיכרון. סגרו אפליקציות אחרות ונסו שוב.")
            } catch (e: Throwable) { Transcriber.release(); _transcription.value = TaskState.Error("התמלול נכשל: ${e.message ?: e::class.simpleName}")
            } finally { ticker.cancel() }
        }
    }

    // ------------------------------------------------------------------ AI transcription (multi-engine + alignment)

    /** Summary of the last AI transcription (engines used, Gemini segments, words to check). */
    val aiReport = MutableStateFlow<String?>(null)
    private var pcmCache: Pair<String, FloatArray>? = null

    private suspend fun projectPcm(p: Project): FloatArray {
        val f = repo.videoFile(p)
        val key = "${f.length()}_${f.lastModified()}"
        pcmCache?.takeIf { it.first == key }?.let { return it.second }
        val pcm = Platform.services.media.decodeAudioMono(f, Transcriber.SAMPLE_RATE)
        Transcriber.normalize(pcm)
        pcmCache = key to pcm
        return pcm
    }

    /**
     * Ozen + Whisper Turbo (if downloaded) + Gemini (if a key is set), then word-by-word forced alignment
     * and quality control. Runs in the background; the editor stays usable.
     */
    fun transcribeAi(language: SpeechLanguage) {
        val p = _project.value ?: return
        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            val dir = models.builtIn.value ?: runCatching { Platform.services.fastModelDir() }.getOrNull().also { models.setBuiltIn(it) }
            if (dir == null) { say("המודל המובנה חסר בגרסה הזו"); return@launch }
            _transcription.value = TaskState.Running("מכין אודיו…", 0f)
            _transcribeSeconds.value = 0
            val ticker = launch { while (true) { delay(1000); _transcribeSeconds.value++ } }
            try {
                val pcm = withContext(Dispatchers.IO) { projectPcm(p) }
                val engine = Transcriber.obtainFastEngine(dir)
                val settings = repo.settings()
                val f = repo.videoFile(p)
                val turbo = models.readyModel()?.first
                val report = il.reelcut.app.asr.AccuratePipeline(engine, java.io.File(projectDir, "asr_cache"))
                    .run(pcm, "${f.length()}_${f.lastModified()}_${language.code}", il.reelcut.app.asr.AccuratePipeline.Options(turbo, settings.geminiKey.ifBlank { null }, settings.geminiModel.ifBlank { il.reelcut.app.asr.GeminiVerifier.DEFAULT_MODEL }, language)) { stage, prog ->
                        _transcription.value = TaskState.Running(stage, prog)
                    }
                val (lines, fixes) = il.reelcut.app.subtitles.PersonalDictionary.apply(Transcriber.groupIntoLines(report.words))
                update { it.copy(captions = lines, captionsEnabled = true) }
                _transcription.value = TaskState.Idle
                val summary = buildString {
                    append("מנועים: ").append(report.engines.joinToString(" + "))
                    if (turbo == null) append(" (הורידו את המודל הגדול כדי להוסיף את Turbo)")
                    if (report.geminiFailed > 0) append(" • Gemini נכשל ב-${report.geminiFailed} קטעים")
                    report.geminiError?.let { append(" (").append(it).append(")") }
                    append(" • ${report.flagged} מילים לבדיקה")
                    if (fixes > 0) append(" • $fixes תיקונים מהמילון")
                    append(" • ${_transcribeSeconds.value} שנ'")
                }
                aiReport.value = summary
                say(if (lines.isEmpty()) "לא זוהה דיבור" else summary)
            } catch (e: CancellationException) { throw e
            } catch (e: OutOfMemoryError) { Transcriber.release(); _transcription.value = TaskState.Error("אין מספיק זיכרון. סגרו אפליקציות אחרות ונסו שוב.")
            } catch (e: Throwable) { _transcription.value = TaskState.Error("התמלול נכשל: ${e.message ?: e::class.simpleName}")
            } finally { ticker.cancel() }
        }
    }

    /** Re-aligns one caption line to the audio (after a manual fix, or on request). */
    fun resyncLine(id: String, quiet: Boolean = false) {
        val p = _project.value ?: return
        val line = p.captions.firstOrNull { it.id == id } ?: return
        if (line.words.isEmpty()) return
        scope.launch {
            try {
                val dir = models.builtIn.value ?: Platform.services.fastModelDir() ?: return@launch
                val pcm = withContext(Dispatchers.IO) { projectPcm(p) }
                val engine = Transcriber.obtainFastEngine(dir)
                val aligner = il.reelcut.app.asr.ForcedAligner(engine)
                val sp = aligner.speech(pcm)
                val aligned = withContext(Dispatchers.Default) {
                    il.reelcut.app.asr.AccuratePipeline.qualityControl(aligner.align(pcm, line.words.map { it.copy(flag = null, conf = 1f) }, sp), sp)
                }
                update { pr -> pr.copy(captions = pr.captions.map { c ->
                    if (c.id != id || c.text != line.text) c
                    else c.copy(words = aligned, startMs = minOf(c.startMs, aligned.first().startMs), endMs = maxOf(aligned.last().endMs, aligned.first().startMs + 300))
                }) }
                if (!quiet) say("השורה סונכרנה מחדש לאודיו")
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { if (!quiet) say("הסנכרון נכשל: ${e.message}") }
        }
    }

    /** Jumps to the next word marked for checking (after the playhead). Returns false if none. */
    fun nextFlagged(): Boolean {
        val p = _project.value ?: return false
        val src = sourcePosition()
        val all = p.captions.flatMap { l -> l.words.filter { it.flag != null }.map { l to it } }.sortedBy { it.second.startMs }
        val hit = all.firstOrNull { it.second.startMs > src + 50 } ?: all.firstOrNull() ?: return false
        val out = mapper.sourceRangeToOutput(hit.second.startMs, hit.second.endMs).firstOrNull()?.first ?: return false
        player.pause(); seekTo(out)
        selectedCaptionId.value = null
        say("לבדיקה: \"${hit.second.text}\" — ${hit.second.flag}")
        return true
    }

    fun flaggedCount(p: Project) = p.captions.sumOf { l -> l.words.count { it.flag != null } }

    /** Seeks to a word (source time) of a caption line. */
    fun seekToSource(sourceMs: Long) {
        val out = mapper.sourceRangeToOutput(sourceMs, sourceMs + 1).firstOrNull()?.first ?: return
        player.pause(); seekTo(out)
    }

    fun cancelTranscription() { Transcriber.abort(); transcribeJob?.cancel(); _transcription.value = TaskState.Idle }
    fun dismissTranscriptionError() { _transcription.value = TaskState.Idle }

    fun setCaptionText(id: String, text: String) = update { p ->
        p.copy(captions = p.captions.mapNotNull { c ->
            if (c.id != id) c else if (text.isBlank()) null else c.copy(text = text.trim(), words = respread(text.trim(), c))
        })
    }

    /** Replace one word (double tap on the preview). Several words share the old word's time; empty deletes it. */
    fun editCaptionWord(id: String, index: Int, newText: String, everywhere: Boolean = false, remember: Boolean = true) {
        val p0 = _project.value ?: return
        val line = p0.captions.firstOrNull { it.id == id } ?: return
        if (index < 0 || index >= line.words.size) { setCaptionText(id, newText); return }
        val old = line.words[index].text
        if (remember && newText.isNotBlank()) il.reelcut.app.subtitles.PersonalDictionary.learn(old, newText)
        val parts = newText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        fun replaceIn(c: CaptionLine, at: Int): CaptionLine? {
            val w = c.words[at]
            val total = parts.sumOf { it.length }.coerceAtLeast(1)
            var t = w.startMs
            val repl = parts.mapIndexed { k, s ->
                val end = if (k == parts.lastIndex) w.endMs else t + (w.endMs - w.startMs) * s.length / total
                CaptionWord(s, t, end).also { t = end }
            }
            val words = c.words.take(at) + repl + c.words.drop(at + 1)
            return if (words.isEmpty()) null else c.copy(words = words, text = words.joinToString(" ") { it.text })
        }
        update { p ->
            p.copy(captions = p.captions.mapNotNull { c ->
                when {
                    c.id == id -> replaceIn(c, index)?.let { nc -> nc.copy(words = nc.words.map { if (it.flag != null) it.copy(flag = null, conf = 1f) else it }) }
                    everywhere -> {
                        var cur: CaptionLine? = c
                        var k = cur!!.words.size - 1
                        while (k >= 0 && cur != null) { if (cur.words[k].text == old) cur = replaceIn(cur, k); k-- }
                        cur
                    }
                    else -> c
                }
            })
        }
        // The new word gets its real time from the audio; the neighbours keep theirs.
        if (newText.isNotBlank()) resyncLine(id, quiet = true)
    }

    fun shiftCaption(id: String, deltaMs: Long) = update { p ->
        p.copy(captions = p.captions.map { c -> if (c.id != id) c else c.shift(deltaMs) }.sortedBy { it.startMs })
    }

    fun setCaptionEdges(id: String, startDelta: Long, endDelta: Long) {
        val c = _project.value?.captions?.firstOrNull { it.id == id } ?: return
        retimeCaption(id, c.startMs + startDelta, c.endMs + endDelta)
    }

    /** New start/end for one caption; word times are stretched proportionally (keeps karaoke timing). */
    fun retimeCaption(id: String, newStart: Long, newEnd: Long, recordUndo: Boolean = true) = update(recordUndo) { p ->
        p.copy(captions = p.captions.map { c ->
            if (c.id != id) c else {
                val s = newStart.coerceAtLeast(0); val e = newEnd.coerceAtLeast(s + 200)
                val oldLen = (c.endMs - c.startMs).coerceAtLeast(1)
                fun map(t: Long) = s + (t - c.startMs).coerceIn(0, oldLen) * (e - s) / oldLen
                c.copy(startMs = s, endMs = e, words = if (c.words.isEmpty()) SubtitleIO.spread(c.text, s, e) else c.words.map { w -> w.copy(startMs = map(w.startMs), endMs = map(w.endMs)) })
            }
        }.sortedBy { it.startMs })
    }

    /** Caption on screen now starts / ends exactly at the playhead. */
    fun captionStartHere(id: String) { val c = _project.value?.captions?.firstOrNull { it.id == id } ?: return; retimeCaption(id, sourcePosition(), c.endMs) }
    fun captionEndHere(id: String) { val c = _project.value?.captions?.firstOrNull { it.id == id } ?: return; retimeCaption(id, c.startMs, sourcePosition()) }

    /** Dragging a caption in the preview moves only that caption (default) or all of them. */
    val dragAllCaptions = MutableStateFlow(false)

    /** The "מודעת AI" dialog is open. */
    val showAiAd = MutableStateFlow(false)

    /** Item selected on the multi-track timeline. */
    val timelineSel = MutableStateFlow<TimelineSel?>(null)

    /** Drag one caption by (dx, dy) in 0..1 units, kept inside the safe zone. */
    fun moveCaption(id: String, dx: Float, dy: Float, recordUndo: Boolean = false) = update(recordUndo) { p ->
        p.copy(captions = p.captions.map { c ->
            if (c.id != id) c else {
                val st = p.styleOf(c)
                c.copy(
                    posX = ((c.posX ?: st.centerX()) + dx).coerceIn(CaptionStyle.SAFE_LEFT + 0.12f, CaptionStyle.SAFE_RIGHT - 0.12f),
                    posY = ((c.posY ?: st.centerY()) + dy).coerceIn(CaptionStyle.SAFE_TOP + 0.04f, CaptionStyle.SAFE_BOTTOM - 0.04f),
                )
            }
        })
    }

    fun resetCaptionPosition(id: String) = update { p -> p.copy(captions = p.captions.map { if (it.id == id) it.copy(posX = null, posY = null) else it }) }

    /** Moves ALL captions earlier/later (fixes a constant sync offset). */
    fun shiftAllCaptions(deltaMs: Long) = update { p -> p.copy(captions = p.captions.map { it.shift(deltaMs) }) }

    private fun CaptionLine.shift(d: Long): CaptionLine {
        val dd = if (startMs + d < 0) -startMs else d
        return copy(startMs = startMs + dd, endMs = endMs + dd, words = words.map { it.copy(startMs = it.startMs + dd, endMs = it.endMs + dd) })
    }

    fun mergeCaptionWithNext(id: String) = update { p ->
        val i = p.captions.indexOfFirst { it.id == id }
        if (i < 0 || i >= p.captions.size - 1) return@update p
        val a = p.captions[i]; val b = p.captions[i + 1]
        p.copy(captions = p.captions.toMutableList().apply { set(i, a.copy(endMs = b.endMs, text = a.text + " " + b.text, words = a.words + b.words)); removeAt(i + 1) })
    }

    /** Splits at a word index (default: the middle), keeping the real word timings. */
    fun splitCaption(id: String, atWord: Int? = null) = update { p ->
        val i = p.captions.indexOfFirst { it.id == id }
        val c = p.captions.getOrNull(i) ?: return@update p
        val words = c.words.ifEmpty { SubtitleIO.spread(c.text, c.startMs, c.endMs) }
        if (words.size < 2) return@update p
        val mid = (atWord ?: (words.size / 2)).coerceIn(1, words.size - 1)
        val w1 = words.subList(0, mid); val w2 = words.subList(mid, words.size)
        val first = c.copy(endMs = w1.last().endMs, text = w1.joinToString(" ") { it.text }, words = w1)
        val second = CaptionLine(startMs = w2.first().startMs, endMs = c.endMs, text = w2.joinToString(" ") { it.text }, words = w2, style = c.style)
        p.copy(captions = p.captions.toMutableList().apply { set(i, first); add(i + 1, second) })
    }

    fun deleteCaption(id: String) = update { p -> p.copy(captions = p.captions.filterNot { it.id == id }) }

    fun addCaptionAtPlayhead() = update { p ->
        val s = mapper.outputToSource(position.value)
        val line = CaptionLine(startMs = s, endMs = s + 2000, text = "כתובית חדשה", words = SubtitleIO.spread("כתובית חדשה", s, s + 2000))
        p.copy(captions = (p.captions + line).sortedBy { it.startMs })
    }.also { selectedCaptionId.value = null }

    /** Style editing target: the selected line's own style or the global one. */
    fun editingStyle(p: Project): CaptionStyle = selectedCaptionId.value?.let { id -> p.captions.firstOrNull { it.id == id }?.let { p.styleOf(it) } } ?: p.captionStyle

    fun updateStyle(recordUndo: Boolean = true, transform: (CaptionStyle) -> CaptionStyle) = update(recordUndo) { p ->
        val id = selectedCaptionId.value
        if (id == null) p.copy(captionStyle = transform(p.captionStyle))
        else p.copy(captions = p.captions.map { if (it.id == id) it.copy(style = transform(p.styleOf(it))) else it })
    }

    /** One click: the current style becomes the global style and every per-line override is removed. */
    fun applyStyleToAll() = update { p ->
        val style = editingStyle(p)
        p.copy(captionStyle = style, captions = p.captions.map { it.copy(style = null) })
    }.also { selectedCaptionId.value = null; say("הסגנון הוחל על כל הכתוביות") }

    fun clearLineStyle(id: String) = update { p -> p.copy(captions = p.captions.map { if (it.id == id) it.copy(style = null) else it }) }

    private fun respread(text: String, old: CaptionLine): List<CaptionWord> {
        val parts = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        return if (old.words.size == parts.size) old.words.mapIndexed { k, w -> w.copy(text = parts[k]) }
        else SubtitleIO.spread(text, old.startMs, old.endMs)
    }

    fun importSubtitles(content: String) {
        val cues = runCatching { SubtitleIO.parse(content) }.getOrDefault(emptyList())
        if (cues.isEmpty()) { say("לא נמצאו כתוביות בקובץ"); return }
        update { it.copy(captions = SubtitleIO.toCaptionLines(cues, mapper), captionsEnabled = true) }
        say("יובאו ${cues.size} כתוביות")
    }

    fun exportSrt(): String = SubtitleIO.toSrt(SubtitleIO.cuesFor(_project.value?.captions.orEmpty(), mapper))
    fun exportVtt(karaoke: Boolean): String = SubtitleIO.toVtt(SubtitleIO.cuesFor(_project.value?.captions.orEmpty(), mapper), karaoke = karaoke)

    // ------------------------------------------------------------------ text layers

    fun addTextLayer(text: String, preset: (TextLayer) -> TextLayer = { it }) {
        val p = _project.value ?: return
        val start = position.value
        val layer = preset(TextLayer(text = text, startMs = start, endMs = (start + 3000).coerceAtMost(p.outputDurationMs).coerceAtLeast(start + 500)))
        update { it.copy(textLayers = it.textLayers + layer) }
        selectedLayerId.value = layer.id
    }

    fun updateLayer(id: String, recordUndo: Boolean = true, transform: (TextLayer) -> TextLayer) = update(recordUndo) { p ->
        p.copy(textLayers = p.textLayers.map { if (it.id == id) transform(it) else it })
    }

    fun deleteLayer(id: String) { update { p -> p.copy(textLayers = p.textLayers.filterNot { it.id == id }) }; if (selectedLayerId.value == id) selectedLayerId.value = null }

    fun duplicateLayer(id: String) {
        val l = _project.value?.textLayers?.firstOrNull { it.id == id } ?: return
        val copy = l.copy(id = UUID.randomUUID().toString(), y = (l.y + 0.08f).coerceAtMost(0.95f))
        update { p -> p.copy(textLayers = p.textLayers + copy) }
        selectedLayerId.value = copy.id
    }

    // ------------------------------------------------------------------ voiceover

    fun startRecording() {
        if (_record.value != RecordState.Idle) return
        val p = _project.value ?: return
        if (position.value >= p.outputDurationMs - 300) seekTo(0)
        recordJob = scope.launch {
            for (n in 3 downTo 1) { _record.value = RecordState.Countdown(n); delay(1000) }
            val rec = Platform.services.createRecorder().also { recorder = it }
            recordStartMs = position.value
            _record.value = RecordState.Recording(0, 0f)
            player.setOriginalVolume(0f)
            player.play()
            val samples = try { rec.record() } catch (e: Exception) { say("המיקרופון לא זמין: ${e.message}"); FloatArray(0) }
            player.pause(); recorder = null
            finishVoice(samples, rec.sampleRate, recordStartMs, "הקלטה")
        }
    }

    fun stopRecording() {
        if (_record.value is RecordState.Countdown) { recordJob?.cancel(); _record.value = RecordState.Idle; return }
        recorder?.stop()
    }

    fun importVoice(file: File) {
        val offset = position.value
        scope.launch {
            _record.value = RecordState.Processing("מפענח קובץ אודיו…")
            try {
                val samples = Platform.services.media.decodeAudioMono(file, AudioMixer.SAMPLE_RATE)
                finishVoice(samples, AudioMixer.SAMPLE_RATE, offset, "קובץ")
            } catch (e: Exception) { _record.value = RecordState.Idle; say("לא ניתן לקרוא את קובץ האודיו") }
        }
    }

    private suspend fun finishVoice(raw: FloatArray, rate: Int, offsetMs: Long, label: String) {
        if (raw.size < rate / 4) { _record.value = RecordState.Idle; return }
        var samples = raw
        if (denoiseVoice.value) {
            _record.value = RecordState.Processing("מסנן רעשי רקע…")
            samples = withContext(Dispatchers.Default) { il.reelcut.app.audio.AudioCleaner.clean(raw, setOf(il.reelcut.app.audio.AudioCleaner.Mode.NOISE)) }
        }
        _record.value = RecordState.Processing("שומר…")
        val name = "voice_${System.currentTimeMillis()}.wav"
        withContext(Dispatchers.IO) { WavIO.write(File(projectDir, name), samples, rate) }
        val clip = VoiceClip(fileName = name, offsetMs = offsetMs, durationMs = samples.size * 1000L / rate, label = label)
        update { it.copy(voiceClips = it.voiceClips + clip) }
        _record.value = RecordState.Idle
        warnTimeline(clip)
    }

    /** Cleans the video's own sound (noise / voice isolation / echo); the result replaces it until restored. */
    fun cleanOriginalAudio(modes: Set<il.reelcut.app.audio.AudioCleaner.Mode>) {
        val p = _project.value ?: return
        if (modes.isEmpty()) return
        scope.launch {
            _audioTask.value = TaskState.Running("מפענח את הקול של הסרטון…", 0.1f)
            try {
                val raw = withContext(Dispatchers.IO) { Platform.services.media.decodeAudioMono(repo.videoFile(p), AudioMixer.SAMPLE_RATE) }
                _audioTask.value = TaskState.Running("מנקה (${modes.joinToString(" + ") { it.label }})…", 0.4f)
                val clean = withContext(Dispatchers.Default) { il.reelcut.app.audio.AudioCleaner.clean(raw, modes) { f -> _audioTask.value = TaskState.Running("מנקה…", 0.4f + 0.5f * f) } }
                val name = "clean_${System.currentTimeMillis()}.wav"
                withContext(Dispatchers.IO) { WavIO.write(File(projectDir, name), clean, AudioMixer.SAMPLE_RATE) }
                update { it.copy(cleanedAudio = name, cleanedLabel = modes.joinToString(" + ") { m -> m.label }) }
                _audioTask.value = TaskState.Idle
                say("הקול נוקה: ${modes.joinToString(" + ") { it.label }}. אפשר להחזיר את המקור.")
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { _audioTask.value = TaskState.Error("הניקוי נכשל: ${e.message}") }
        }
    }

    fun restoreOriginalAudio() = update { it.copy(cleanedAudio = null, cleanedLabel = null) }

    // ------------------------------------------------------------------ background removal

    /** Finds the person in every frame once (MODNet), then the background can be switched freely. */
    fun removeBackground(mode: il.reelcut.app.model.BgMode) {
        val p = _project.value ?: return
        if (p.bgRemoval != null) { update { it.copy(bgRemoval = it.bgRemoval?.copy(mode = mode)) }; return }
        scope.launch {
            _audioTask.value = TaskState.Running("מכין הסרת רקע…", 0f)
            try {
                val (masks, blur, n) = withContext(Dispatchers.Default) {
                    il.reelcut.app.ai.BackgroundRemover.run(repo.videoFile(p), p.sourceDurationMs, projectDir) { s, f -> _audioTask.value = TaskState.Running(s, f) }
                }
                update { it.copy(bgRemoval = il.reelcut.app.model.BgRemoval(masks, n, il.reelcut.app.ai.BackgroundRemover.FPS, mode = mode, blurDir = blur)) }
                _audioTask.value = TaskState.Idle
                say("הרקע הוסר. אפשר להחליף בין צבע, טשטוש ותמונה.")
            } catch (e: CancellationException) { _audioTask.value = TaskState.Idle; throw e
            } catch (e: Throwable) { _audioTask.value = TaskState.Error("הסרת הרקע נכשלה: ${e.message}") }
        }
    }

    fun setBgColor(color: Int) = update { it.copy(bgRemoval = it.bgRemoval?.copy(mode = il.reelcut.app.model.BgMode.COLOR, color = color)) }

    fun setBgImage(file: File) {
        scope.launch {
            val name = "bg_image_${System.currentTimeMillis()}.${file.extension.ifBlank { "jpg" }}"
            withContext(Dispatchers.IO) { file.copyTo(File(projectDir, name), overwrite = true) }
            update { it.copy(bgRemoval = it.bgRemoval?.copy(mode = il.reelcut.app.model.BgMode.IMAGE, imageFile = name)) }
        }
    }

    fun clearBackground() = update { it.copy(bgRemoval = null) }

    /** One button: dead air (silences + breaths) out of every voice clip, or out of the video itself if there are none. */
    fun removeDeadAir() {
        val p = _project.value ?: return
        if (p.voiceClips.isNotEmpty()) { p.voiceClips.forEach { removeSilences(it.id) }; return }
        scope.launch {
            _audioTask.value = TaskState.Running("מזהה שתיקות ונשימות בסרטון…", 0.2f)
            try {
                val pcm = withContext(Dispatchers.IO) { Platform.services.media.decodeAudioMono(repo.videoFile(p), AudioMixer.SAMPLE_RATE) }
                val r = withContext(Dispatchers.Default) { SilenceRemover.process(pcm, AudioMixer.SAMPLE_RATE, silenceSettings.value) }
                if (r.keptRanges.isEmpty()) { _audioTask.value = TaskState.Idle; say("לא נמצא דיבור בסרטון"); return@launch }
                update { pr ->
                    val segs = pr.segments.flatMap { seg ->
                        r.keptRanges.mapNotNull { k ->
                            val a = maxOf(seg.sourceStartMs, k.first); val b = minOf(seg.sourceEndMs, k.last)
                            if (b - a >= 120) il.reelcut.app.model.Segment(sourceStartMs = a, sourceEndMs = b, zoom = seg.zoom) else null
                        }
                    }
                    if (segs.isEmpty()) pr else pr.copy(segments = segs)
                }
                _audioTask.value = TaskState.Idle
                say("הוסרו %.1f שנ' של שתיקות ונשימות מהסרטון. אפשר לבטל עם ↶".format(r.removedMs / 1000.0))
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { _audioTask.value = TaskState.Error("ההסרה נכשלה: ${e.message}") }
        }
    }

    /** Dead-air removal: cuts long silences/breaths and joins speech with crossfades. Re-runnable, restorable. */
    fun removeSilences(clipId: String) {
        val clip = _project.value?.voiceClips?.firstOrNull { it.id == clipId } ?: return
        val settings = silenceSettings.value
        scope.launch {
            _audioTask.value = TaskState.Running("מזהה קטעים מתים…", 0.3f)
            try {
                val sourceName = clip.originalFileName ?: clip.fileName
                val result = withContext(Dispatchers.Default) {
                    val wav = WavIO.read(File(projectDir, sourceName))
                    SilenceRemover.process(wav.samples, wav.sampleRate, settings) to wav.sampleRate
                }
                val (r, rate) = result
                if (r.samples.isEmpty()) { say("לא נמצא דיבור בקטע"); _audioTask.value = TaskState.Idle; return@launch }
                val name = "voice_tight_${System.currentTimeMillis()}.wav"
                withContext(Dispatchers.IO) { WavIO.write(File(projectDir, name), r.samples, rate) }
                val updated = clip.copy(fileName = name, originalFileName = sourceName, durationMs = r.outputMs, removedMs = r.removedMs)
                update { p -> p.copy(voiceClips = p.voiceClips.map { if (it.id == clipId) updated else it }) }
                _audioTask.value = TaskState.Idle
                say("הוסרו %.1f שנ' של שקט (%d קטעי דיבור חוברו)".format(r.removedMs / 1000.0, r.keptRanges.size))
                warnTimeline(updated)
            } catch (e: Exception) { _audioTask.value = TaskState.Error("העיבוד נכשל: ${e.message}") }
        }
    }

    fun restoreOriginalVoice(clipId: String) = update { p ->
        p.copy(voiceClips = p.voiceClips.map { c ->
            if (c.id != clipId || c.originalFileName == null) c else {
                val wav = runCatching { WavIO.read(File(projectDir, c.originalFileName)) }.getOrNull()
                c.copy(fileName = c.originalFileName, originalFileName = null, removedMs = 0, durationMs = wav?.let { it.samples.size * 1000L / it.sampleRate } ?: c.durationMs)
            }
        })
    }

    fun alignVoiceToStart(clipId: String) = update { p -> p.copy(voiceClips = p.voiceClips.map { if (it.id == clipId) it.copy(offsetMs = 0) else it }) }
    fun moveVoiceToPlayhead(clipId: String) = update { p -> p.copy(voiceClips = p.voiceClips.map { if (it.id == clipId) it.copy(offsetMs = position.value) else it }) }
    fun deleteVoiceClip(id: String) = update { p -> p.copy(voiceClips = p.voiceClips.filterNot { it.id == id }) } // file kept for undo

    private fun warnTimeline(c: VoiceClip) {
        val p = _project.value ?: return
        SilenceRemover.timelineWarning(c.offsetMs, c.durationMs, p.outputDurationMs)?.let { say(it) }
    }

    fun voiceWarning(c: VoiceClip): String? = _project.value?.let { SilenceRemover.timelineWarning(c.offsetMs, c.durationMs, it.outputDurationMs) }

    // ------------------------------------------------------------------ music

    fun previewLibraryTrack(spec: MusicSynth.Spec) {
        scope.launch {
            _audioTask.value = TaskState.Running("מכין את \"${spec.title}\"…", 0.5f)
            val f = withContext(Dispatchers.Default) { MusicLibrary.renderToFile(spec, File(Platform.services.cacheDir, "music")) }
            _audioTask.value = TaskState.Idle
            audioPreview.play(f)
        }
    }

    fun stopPreview() = audioPreview.stop()

    fun useLibraryTrack(spec: MusicSynth.Spec) {
        audioPreview.stop()
        scope.launch {
            _audioTask.value = TaskState.Running("מוסיף מוזיקה…", 0.5f)
            val cached = withContext(Dispatchers.Default) { MusicLibrary.renderToFile(spec, File(Platform.services.cacheDir, "music")) }
            val target = File(projectDir, "music_${System.currentTimeMillis()}.wav")
            withContext(Dispatchers.IO) { cached.copyTo(target, overwrite = true) }
            addMusicTrack(MusicTrack(libraryId = spec.id, title = spec.title, fileName = target.name, trackDurationMs = spec.durationMs))
            _audioTask.value = TaskState.Idle
        }
    }

    fun importMusic(file: File) {
        scope.launch {
            _audioTask.value = TaskState.Running("מפענח מוזיקה…", 0.4f)
            try {
                val pcm = Platform.services.media.decodeAudioMono(file, AudioMixer.SAMPLE_RATE)
                val target = File(projectDir, "music_${System.currentTimeMillis()}.wav")
                withContext(Dispatchers.IO) { WavIO.write(target, pcm, AudioMixer.SAMPLE_RATE) }
                addMusicTrack(MusicTrack(title = file.nameWithoutExtension, fileName = target.name, trackDurationMs = pcm.size * 1000L / AudioMixer.SAMPLE_RATE))
                _audioTask.value = TaskState.Idle
            } catch (e: Exception) { _audioTask.value = TaskState.Error("לא ניתן לקרוא את הקובץ") }
        }
    }

    fun updateMusic(recordUndo: Boolean = true, t: (MusicTrack) -> MusicTrack) = update(recordUndo) { p -> p.music?.let { p.copy(music = t(it)) } ?: p }
    fun removeMusic() = update { it.copy(music = it.extraMusic.firstOrNull()?.copy(offsetMs = 0, lengthMs = null, loop = true), extraMusic = it.extraMusic.drop(1)) }

    /** First track becomes the background music; later ones are added at the playhead as separate clips. */
    private fun addMusicTrack(t: MusicTrack) {
        update { p ->
            if (p.music == null) p.copy(music = t)
            else p.copy(extraMusic = p.extraMusic + t.copy(offsetMs = position.value, loop = false))
        }
        if (_project.value?.extraMusic?.isNotEmpty() == true) say("נוספה רצועת מוזיקה במיקום הנוכחי. אפשר לגרור אותה בציר הזמן.")
    }

    private fun remix(p: Project) {
        mixJob?.cancel()
        mixJob = scope.launch {
            val mix = AudioMixer.mix(p, projectDir)
            voiceSpeech = mix.voiceSpeech
            player.setBackgroundTrack(mix.file)
        }
    }

    // ------------------------------------------------------------------ filler words

    /** Counts hesitation words in the captions ("אממ", "אה", um…); with [soft] also "כאילו", "בעצם", "נגיד". */
    fun countFillers(soft: Boolean): Int = _project.value?.captions?.sumOf { l -> l.words.count { isFiller(it.text, soft) } } ?: 0

    private fun isFiller(word: String, soft: Boolean): Boolean {
        val k = il.reelcut.app.subtitles.PersonalDictionary.key(word).lowercase()
        if (k.isEmpty()) return false
        if (HESITATION.matches(k)) return true
        return soft && k in SOFT_FILLERS
    }

    /** Cuts every filler word out of the video (source ranges) and out of the captions. One undo step. */
    fun removeFillers(soft: Boolean) {
        val p = _project.value ?: return
        val ranges = p.captions.flatMap { l -> l.words.filter { isFiller(it.text, soft) }.map { (it.startMs - 30).coerceAtLeast(0) to it.endMs + 30 } }
            .sortedBy { it.first }
            .fold(mutableListOf<Pair<Long, Long>>()) { acc, r -> if (acc.isNotEmpty() && r.first <= acc.last().second) acc[acc.lastIndex] = acc.last().first to maxOf(acc.last().second, r.second) else acc += r; acc }
        if (ranges.isEmpty()) { say("לא נמצאו מילות מילוי"); return }
        val count = countFillers(soft)
        update { pr ->
            val segs = pr.segments.flatMap { seg ->
                var pieces = listOf(seg.sourceStartMs to seg.sourceEndMs)
                for ((a, b) in ranges) pieces = pieces.flatMap { (s0, e0) ->
                    if (b <= s0 || a >= e0) listOf(s0 to e0) else listOf(s0 to a, b to e0).filter { it.second - it.first >= 80 }
                }
                pieces.mapIndexed { i, (s0, e0) -> if (i == 0) seg.copy(sourceStartMs = s0, sourceEndMs = e0) else Segment(sourceStartMs = s0, sourceEndMs = e0) }
            }
            val caps = pr.captions.mapNotNull { l ->
                if (l.words.isEmpty()) return@mapNotNull l
                val ws = l.words.filterNot { isFiller(it.text, soft) }
                when {
                    ws.size == l.words.size -> l
                    ws.isEmpty() -> null
                    else -> l.copy(words = ws, text = ws.joinToString(" ") { it.text }, startMs = maxOf(l.startMs, ws.first().startMs), endMs = minOf(l.endMs, ws.last().endMs).coerceAtLeast(ws.first().startMs + 200))
                }
            }
            if (segs.isEmpty()) pr else pr.copy(segments = segs, captions = caps)
        }
        say("הוסרו $count מילות מילוי מהסרטון ומהכתוביות. אפשר לבטל עם ↶")
    }

    // ------------------------------------------------------------------ export

    /** (current, total) while exporting several hook versions; null otherwise. */
    val variantProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    private var variantJob: kotlinx.coroutines.Job? = null

    /** The opening text (first text layer that starts in the first second), if there is one. */
    fun hookText(p: Project): String? = p.textLayers.filter { it.startMs < 1000 }.minByOrNull { it.startMs }?.text

    /** Exports one video per hook text (A/B testing in Meta/TikTok). The project itself is not changed. */
    fun exportVariants(settings: ExportSettings, hooks: List<String>) {
        val p = _project.value ?: return
        val clean = hooks.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.size < 2) { export(settings); return }
        player.pause()
        variantJob?.cancel()
        variantJob = scope.launch {
            saveJob?.cancel()
            val hookId = p.textLayers.filter { it.startMs < 1000 }.minByOrNull { it.startMs }?.id
            try {
                for ((i, h) in clean.withIndex()) {
                    variantProgress.value = i + 1 to clean.size
                    val v = if (hookId != null) p.copy(textLayers = p.textLayers.map { if (it.id == hookId) it.copy(text = h) else it })
                    else p.copy(textLayers = p.textLayers + TextLayer(
                        text = h, startMs = 0, endMs = minOf(3000L, p.outputDurationMs), y = 0.22f, sizeFraction = 0.055f,
                        background = il.reelcut.app.model.TextBackground.ROUNDED, backgroundColor = 0xF2FFFFFF.toInt(), color = 0xFF111111.toInt(), shadow = false,
                    ))
                    repo.save(v)
                    il.reelcut.app.platform.ExportState.reset()
                    Platform.services.exporter.start(p.id, settings)
                    val end = il.reelcut.app.platform.ExportState.status.first { it is il.reelcut.app.platform.ExportStatus.Done || it is il.reelcut.app.platform.ExportStatus.Failed }
                    if (end is il.reelcut.app.platform.ExportStatus.Failed) break
                }
            } finally {
                withContext(NonCancellable) { repo.save(_project.value ?: p) }
                variantProgress.value = null
            }
        }
    }

    fun cancelVariants() { variantJob?.cancel(); Platform.services.exporter.cancel() }

    fun export(settings: ExportSettings) {
        val p = _project.value ?: return
        player.pause()
        scope.launch {
            saveJob?.cancel()
            repo.save(p)
            Platform.services.exporter.start(p.id, settings)
        }
    }

    fun close() {
        _project.value?.let { p -> runBlocking { repo.save(p) } }
        recorder?.stop()
        player.release(); audioPreview.release()
        scope.cancel()
    }

    companion object {
        private val open = HashMap<String, EditorController>()
        /** One controller per open project; survives Android activity re-creation. */
        fun obtain(projectId: String, models: ModelManager) = open.getOrPut(projectId) { EditorController(projectId, models) }
        fun release(projectId: String) { open.remove(projectId)?.close() }
    }
}

private val HESITATION = Regex("^(א+ה*|א+מ+|א+ם{2,}|ה+מ+|א+הה+|u+m+|u+h+|e+r+m+|h+m+|a+h+)$")
private val SOFT_FILLERS = setOf("כאילו", "בעצם", "נגיד", "יעני", "like")
