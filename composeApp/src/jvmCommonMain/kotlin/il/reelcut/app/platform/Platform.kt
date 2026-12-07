package il.reelcut.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import il.reelcut.app.model.ColorFilters
import il.reelcut.app.model.Segment
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The seam between the shared app (editor, engine, UI) and each platform:
 * Android uses Media3 / ExoPlayer / AudioRecord, Desktop uses FFmpeg (JavaCV) / Java Sound.
 */
interface PlatformServices {
    val isDesktop: Boolean
    /** Persistent app storage (projects, models, settings). */
    val dataDir: File
    val cacheDir: File
    val media: MediaIO
    val exporter: Exporter
    fun createPlayer(): PreviewPlayer
    fun createRecorder(): VoiceRecorderService
    /** Plays a single audio file (music library preview). */
    fun createAudioPreview(): AudioPreview
    /** Ask the OS to run the 48-hour cleanup periodically, even when the app is closed (where possible). */
    fun scheduleDraftCleanup()
    /** Folder of the FAST Hebrew model (Ozen-v1 ONNX) shipped inside the app, or null if this build has none. */
    suspend fun fastModelDir(): File?
    /** Short Hebrew demo clip shipped with the app (for the sample project); null if missing. */
    suspend fun demoVideo(): File? = null
    /** Person-matting model (MODNet, ONNX) shipped with the app; null if missing. */
    suspend fun mattingModel(): File? = null
    fun createMatting(model: File, threads: Int): il.reelcut.app.ai.Matting = error("not available")
    fun createFastEngine(dir: File, threads: Int): il.reelcut.app.asr.FastAsrEngine
    /** Open an exported video in the system player / file manager. */
    fun openExternally(location: String)
    fun share(location: String)
}

object Platform {
    lateinit var services: PlatformServices
}

data class VideoInfo(val width: Int, val height: Int, val durationMs: Long, val frameRate: Float, val hasAudio: Boolean)

class NoAudioTrackException : Exception("No audio track")

interface MediaIO {
    /** Decodes the audio of any video/audio file to mono float PCM at [sampleRate]. */
    suspend fun decodeAudioMono(file: File, sampleRate: Int, onProgress: (Float) -> Unit = {}): FloatArray
    fun probe(file: File): VideoInfo
    fun thumbnails(file: File, durationMs: Long, count: Int, heightPx: Int): List<ImageBitmap>
    /** Saves one frame as JPEG (draft card picture). */
    fun writeThumbnail(video: File, atMs: Long, out: File)
    fun loadImage(file: File): ImageBitmap?
    /** Saves the frame closest to [atMs] (exact, not the nearest keyframe) as JPEG, short side [shortSide]. */
    fun writeFrame(video: File, atMs: Long, shortSide: Int, out: File) = writeThumbnail(video, atMs, out)
    /**
     * Writes frames of [file] from 0 to [maxMs] at [fps] as JPEG (f_00000.jpg …) into [outDir],
     * scaled so the short side is [shortSide]. Returns the number of frames written.
     */
    fun extractFrames(file: File, maxMs: Long, fps: Float, shortSide: Int, outDir: File, onProgress: (Float) -> Unit = {}): Int
    /** Writes ARGB pixels as PNG (keeps transparency). */
    fun writePng(argb: IntArray, width: Int, height: Int, out: File)
}

/** Plays the edited video (clips in order) plus the background track (voiceover + music). */
interface PreviewPlayer {
    val positionMs: StateFlow<Long>
    val playing: StateFlow<Boolean>
    fun load(video: File, segments: List<Segment>, startAtMs: Long)
    fun setBackgroundTrack(file: File?)
    /** Gain of the original video audio, called every frame (ducking). */
    fun setOriginalVolume(volume: Float)
    fun setBackgroundVolume(volume: Float)
    fun setFilters(filters: ColorFilters)
    fun play()
    fun pause()
    fun seekTo(outputMs: Long)
    fun setOnEnded(callback: () -> Unit)
    fun release()
}

interface AudioPreview {
    val playing: StateFlow<Boolean>
    fun play(file: File, startMs: Long = 0)
    fun stop()
    fun release()
}

interface VoiceRecorderService {
    val level: Float
    val sampleRate: Int
    /** Records until [stop]; returns mono samples at [sampleRate]. */
    suspend fun record(): FloatArray
    fun stop()
}

enum class ExportResolution(val label: String, val maxShortSide: Int?) {
    ORIGINAL("מקור", null), P1080("1080p", 1080), P720("720p", 720)
}

data class ExportSettings(
    val resolution: ExportResolution = ExportResolution.P1080,
    val cap30fps: Boolean = false,
    /** Also write .srt next to the exported video (desktop) / into Downloads (Android). */
    val alsoSrt: Boolean = false,
)

interface Exporter {
    fun start(projectId: String, settings: ExportSettings)
    fun cancel()
}

/** Platform UI pieces used by the shared Compose screens. */
interface PlatformUi {
    @Composable fun VideoSurface(player: PreviewPlayer, modifier: Modifier)
    /** Returns a launcher; the picked file is a local copy the app can read. */
    @Composable fun rememberFilePicker(mimeTypes: List<String>, onPicked: (File?) -> Unit): () -> Unit
    /** Returns a function that asks where to save a text file, then writes [content]. */
    @Composable fun rememberTextSaver(onDone: (Boolean) -> Unit): (suggestedName: String, mimeType: String, content: String) -> Unit
    @Composable fun rememberMicPermission(onGranted: () -> Unit): () -> Unit
    @Composable fun rememberExportPermission(onDone: () -> Unit): () -> Unit
    /** Android system back button; no-op on desktop (Esc is handled by the editor's shortcuts). */
    @Composable fun BackHandler(onBack: () -> Unit)
}

val LocalPlatformUi = staticCompositionLocalOf<PlatformUi> { error("PlatformUi not provided") }
