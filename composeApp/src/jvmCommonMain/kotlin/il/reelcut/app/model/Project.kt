package il.reelcut.app.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * A whole editing project, saved as JSON in its own folder.
 *
 * Time conventions:
 * - "source time": position inside the original video file (captions use it: they come from its audio).
 * - "output time": position inside the edited result, after trims/splits (text layers, voiceover, music).
 */
@Serializable
data class Project(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Locked drafts are never deleted by the automatic 48-hour cleanup. */
    val locked: Boolean = false,
    val videoFileName: String,
    /** Display size (already rotated). */
    val videoWidth: Int,
    val videoHeight: Int,
    val sourceDurationMs: Long,
    val frameRate: Float = 30f,
    val segments: List<Segment>,
    val captions: List<CaptionLine> = emptyList(),
    val captionStyle: CaptionStyle = CaptionStyle.preset(CaptionPreset.KARAOKE),
    val captionsEnabled: Boolean = true,
    val textLayers: List<TextLayer> = emptyList(),
    val voiceClips: List<VoiceClip> = emptyList(),
    val music: MusicTrack? = null,
    /** More music clips on the timeline (each with its own position and length). */
    val extraMusic: List<MusicTrack> = emptyList(),
    /** B-roll cutaways over the main video. */
    val bRolls: List<BRoll> = emptyList(),
    /** Cleaned copy of the video's own sound (48 kHz WAV, source time) that replaces it; null = original. */
    val cleanedAudio: String? = null,
    /** What was done to it, e.g. "ניקוי רעשים + הסרת הד". */
    val cleanedLabel: String? = null,
    /** Background replacement behind the person (masks computed once, applied in preview and export). */
    val bgRemoval: BgRemoval? = null,
    val originalVolume: Float = 1f,
    val duckingEnabled: Boolean = true,
    /** Original-audio gain while the voiceover speaks (0..1). */
    val duckLevel: Float = 0.2f,
    val filters: ColorFilters = ColorFilters(),
    val motion: MotionEffects = MotionEffects(),
) {
    val outputDurationMs: Long get() = segments.sumOf { it.durationMs }

    /** Style of one caption line: its own override, or the global style. */
    fun styleOf(line: CaptionLine): CaptionStyle = line.style ?: captionStyle

    /** Main background track first, then the extra clips. */
    val allMusic: List<MusicTrack> get() = listOfNotNull(music) + extraMusic
}

@Serializable
data class Segment(
    val id: String = UUID.randomUUID().toString(),
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    /** Framing of this clip: 1 = as shot, 1.15 = punch-in (UGC jump-cut look). */
    val zoom: Float = 1f,
) {
    val durationMs: Long get() = (sourceEndMs - sourceStartMs).coerceAtLeast(0)
}

@Serializable
enum class BgMode(val label: String) { COLOR("צבע"), BLUR("טשטוש"), IMAGE("תמונה") }

/** Person masks of the source video (PNG, alpha = person) at [fps] in source time, plus how to fill the background. */
@Serializable
data class BgRemoval(
    val masksDir: String,
    val frameCount: Int,
    val fps: Float,
    val mode: BgMode = BgMode.BLUR,
    val color: Int = 0xFFE0F2FE.toInt(),
    /** Image file inside the project (IMAGE mode). */
    val imageFile: String? = null,
    /** Tiny frames for the blurred background (BLUR mode), same numbering as the masks. */
    val blurDir: String? = null,
)

/** A B-roll cutaway: full-frame clip shown over the talking head while its sound continues. */
@Serializable
data class BRoll(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    /** Folder (inside the project) with the clip's frames as JPEG: f_00000.jpg … */
    val framesDir: String,
    val frameCount: Int,
    val fps: Float,
    /** Position on the timeline (output time). */
    val startMs: Long,
    val durationMs: Long,
)

// ------------------------------------------------------------------ captions

@Serializable
data class CaptionWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    /** 0..1: how sure the recognizers and the aligner are about this word (1 = sure). */
    val conf: Float = 1f,
    /** Why the word should be checked by a person (null = nothing suspicious). */
    val flag: String? = null,
)

@Serializable
data class CaptionLine(
    val id: String = UUID.randomUUID().toString(),
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<CaptionWord> = emptyList(),
    /** Per-line override; null = use the project's global caption style. */
    val style: CaptionStyle? = null,
    /** Own position (0..1 centre) after dragging just this caption; null = follow the style's position. */
    val posX: Float? = null,
    val posY: Float? = null,
)

/** The five caption looks. Each is a starting point; every field can then be changed. */
@Serializable
enum class CaptionPreset(val label: String) {
    /** Clean/classic (UGC, brand): semi-transparent dark rounded box, readable text. */
    CLASSIC("קלאסי עם רקע"),
    /** Bold Meta/TikTok ad: heavy text, thick stroke, strong shadow. */
    BOLD_AD("מודעה בולטת"),
    /** Active-word highlight (karaoke): color, size or a box behind the spoken word. */
    KARAOKE("הדגשת מילים"),
    /** Minimal: no background, light weight. Fashion, lifestyle, product. */
    MINIMAL("מינימליסטי"),
    /** Punchy/comic: heavy letters, slight tilt, short pop-in per line. */
    PUNCHY("קצבי / קומי"),
    /** Headline words: huge heavy words in the middle of the frame, 1–2 at a time, soft drop shadow. */
    HEADLINE("מילים גדולות באמצע"),
    /** UGC "talk" (reference A): whole sentence above the head, thin white, key word in pink. */
    UGC_TALK("UGC שיחה (למעלה)"),
    /** UGC "energy" (reference B): 1–3 heavy words mid-low, black outline, key word bigger in red. */
    UGC_ENERGY("UGC אנרגיה"),
    /** UGC "unboxing" (reference C): 2–3 words mid-low, key word huge in yellow. */
    UGC_UNBOX("UGC פתיחת מוצר"),
}

@Serializable
enum class HighlightMode(val label: String) { COLOR("צבע"), SCALE("הגדלה"), BOX("קופסה") }

@Serializable
enum class CaptionAlign(val label: String) { START("ימין"), CENTER("מרכז"), END("שמאל") }

@Serializable
enum class CaptionAnchor(val label: String) { TOP("למעלה"), MIDDLE("אמצע"), BOTTOM("למטה"), FREE("חופשי") }

@Serializable
data class CaptionStyle(
    val preset: CaptionPreset = CaptionPreset.KARAOKE,
    val fontId: String = "heebo_900",
    /** Text height as a fraction of the frame height. */
    val sizeFraction: Float = 0.042f,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val textOpacity: Float = 1f,
    /** Background box (CLASSIC) or highlight box (KARAOKE + BOX). */
    val backgroundColor: Int = 0xFF000000.toInt(),
    val backgroundOpacity: Float = 0.6f,
    val showBackground: Boolean = false,
    val highlightColor: Int = 0xFFFFD400.toInt(),
    val highlightMode: HighlightMode = HighlightMode.COLOR,
    val highlightActiveWord: Boolean = true,
    /** Stroke width as a fraction of the text size (0 = none). */
    val strokeWidth: Float = 0.12f,
    val strokeColor: Int = 0xFF000000.toInt(),
    /** 0..1 shadow strength. */
    val shadow: Float = 0.6f,
    val align: CaptionAlign = CaptionAlign.CENTER,
    val anchor: CaptionAnchor = CaptionAnchor.BOTTOM,
    /** Free position (anchor FREE), center of the caption, normalized; clamped inside the safe zone. */
    val x: Float = 0.5f,
    val y: Float = 0.68f,
    /** Slight tilt in degrees (PUNCHY). */
    val tiltDeg: Float = 0f,
    /** Short pop-in at the start of each line (PUNCHY) or word group (HEADLINE). */
    val popIn: Boolean = false,
    /** Show only N words at a time, following speech (HEADLINE). 0 = the whole line. */
    val wordsPerChunk: Int = 0,
    /** Soft offset drop shadow (HEADLINE look) instead of a tight glow. */
    val dropShadow: Boolean = false,
    /** Emphasise the key word of each caption (not the spoken one): colour + [keywordScale]. UGC presets. */
    val highlightKeyword: Boolean = false,
    val keywordScale: Float = 1.18f,
) {
    companion object {
        /** Safe area for captions inside TikTok/Reels UI (normalized). */
        const val SAFE_LEFT = 0.06f
        const val SAFE_RIGHT = 0.83f
        const val SAFE_TOP = 0.10f
        const val SAFE_BOTTOM = 0.79f

        fun preset(p: CaptionPreset): CaptionStyle = when (p) {
            CaptionPreset.CLASSIC -> CaptionStyle(
                preset = p, fontId = "heebo_700", sizeFraction = 0.036f, showBackground = true,
                backgroundColor = 0xFF000000.toInt(), backgroundOpacity = 0.62f, strokeWidth = 0f, shadow = 0f,
                highlightActiveWord = false,
            )
            CaptionPreset.BOLD_AD -> CaptionStyle(
                preset = p, fontId = "heebo_900", sizeFraction = 0.05f, strokeWidth = 0.2f, shadow = 1f,
                highlightActiveWord = false,
            )
            CaptionPreset.KARAOKE -> CaptionStyle(
                preset = p, fontId = "heebo_900", sizeFraction = 0.044f, strokeWidth = 0.12f, shadow = 0.6f,
                highlightActiveWord = true, highlightMode = HighlightMode.COLOR,
            )
            CaptionPreset.MINIMAL -> CaptionStyle(
                preset = p, fontId = "heebo_400", sizeFraction = 0.032f, strokeWidth = 0f, shadow = 0.35f,
                highlightActiveWord = false,
            )
            CaptionPreset.PUNCHY -> CaptionStyle(
                preset = p, fontId = "secular_one", sizeFraction = 0.05f, strokeWidth = 0.16f, shadow = 0.8f,
                highlightColor = 0xFF00E5FF.toInt(), highlightActiveWord = true, highlightMode = HighlightMode.SCALE,
                tiltDeg = -4f, popIn = true,
            )
            CaptionPreset.HEADLINE -> CaptionStyle(
                preset = p, fontId = "heebo_900", sizeFraction = 0.078f, strokeWidth = 0f, shadow = 0.9f,
                dropShadow = true, anchor = CaptionAnchor.MIDDLE, highlightActiveWord = false,
                wordsPerChunk = 2, popIn = true,
            )
            CaptionPreset.UGC_TALK -> CaptionStyle(
                preset = p, fontId = "heebo_700", sizeFraction = 0.034f, strokeWidth = 0f, shadow = 0.7f,
                anchor = CaptionAnchor.TOP, highlightActiveWord = false, highlightKeyword = true,
                highlightColor = 0xFFFF6FCF.toInt(), highlightMode = HighlightMode.COLOR, keywordScale = 1f,
            )
            CaptionPreset.UGC_ENERGY -> CaptionStyle(
                preset = p, fontId = "heebo_900", sizeFraction = 0.05f, strokeWidth = 0.18f, shadow = 0.9f,
                anchor = CaptionAnchor.BOTTOM, wordsPerChunk = 3, popIn = true, highlightActiveWord = false,
                highlightKeyword = true, highlightColor = 0xFFFF3B30.toInt(), highlightMode = HighlightMode.SCALE, keywordScale = 1.35f,
            )
            CaptionPreset.UGC_UNBOX -> CaptionStyle(
                preset = p, fontId = "heebo_900", sizeFraction = 0.046f, strokeWidth = 0.16f, shadow = 0.9f,
                anchor = CaptionAnchor.BOTTOM, wordsPerChunk = 3, popIn = true, highlightActiveWord = false,
                highlightKeyword = true, highlightColor = 0xFFFFC21A.toInt(), highlightMode = HighlightMode.SCALE, keywordScale = 1.6f,
            )
        }
    }

    /** Vertical center actually used (anchors map to fixed positions inside the safe zone). */
    fun centerY(): Float = when (anchor) {
        CaptionAnchor.TOP -> 0.20f
        CaptionAnchor.MIDDLE -> 0.50f
        CaptionAnchor.BOTTOM -> 0.68f
        CaptionAnchor.FREE -> y.coerceIn(SAFE_TOP + 0.04f, SAFE_BOTTOM - 0.04f)
    }

    fun centerX(): Float = if (anchor == CaptionAnchor.FREE) x.coerceIn(SAFE_LEFT + 0.12f, SAFE_RIGHT - 0.12f) else 0.5f
}

// ------------------------------------------------------------------ text layers

@Serializable
enum class TextBackground { NONE, BOX, ROUNDED }

@Serializable
enum class TextDirectionMode { AUTO, RTL, LTR }

/** Small vector icon drawn after the text (CTA pills such as "הרשמה כמנוי 🔗"). */
@Serializable
enum class TextIcon(val label: String) { NONE("ללא"), LINK("קישור"), ARROW("חץ"), CART("עגלה"), BELL("פעמון") }

@Serializable
enum class AnimIn { NONE, FADE, POP, SLIDE_UP, TYPEWRITER }

@Serializable
enum class AnimOut { NONE, FADE, POP, SLIDE_DOWN }

@Serializable
data class TextLayer(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val fontId: String = "heebo_900",
    val sizeFraction: Float = 0.05f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val background: TextBackground = TextBackground.NONE,
    val backgroundColor: Int = 0xE6000000.toInt(),
    val shadow: Boolean = true,
    val outline: Boolean = false,
    val outlineColor: Int = 0xFF000000.toInt(),
    val x: Float = 0.5f,
    val y: Float = 0.2f,
    val rotationDeg: Float = 0f,
    val scale: Float = 1f,
    val startMs: Long = 0,
    val endMs: Long = 3000,
    val animIn: AnimIn = AnimIn.POP,
    val animOut: AnimOut = AnimOut.FADE,
    val direction: TextDirectionMode = TextDirectionMode.AUTO,
    val icon: TextIcon = TextIcon.NONE,
    val iconColor: Int = 0xFF1E88FF.toInt(),
)

// ------------------------------------------------------------------ audio

@Serializable
data class VoiceClip(
    val id: String = UUID.randomUUID().toString(),
    /** WAV inside the project folder that is played (denoised, maybe with silences removed). */
    val fileName: String,
    /** The recording before silence removal, kept so it can be re-processed or restored. */
    val originalFileName: String? = null,
    val offsetMs: Long,
    val durationMs: Long,
    /** Trim from the start of the file (after splitting or trimming on the timeline). */
    val trimStartMs: Long = 0,
    val gain: Float = 1f,
    val label: String = "",
    /** Milliseconds removed by dead-air removal (0 = not processed). */
    val removedMs: Long = 0,
)

@Serializable
enum class MusicCategory(val label: String) {
    ENERGETIC("קצבי ואנרגטי"),
    MODERN("מודרני / מינימליסטי"),
    CALM("רגוע ואלגנטי"),
    HYPE("אלקטרוני / הייפ"),
    ACOUSTIC("אקוסטי / טבעי"),
}

@Serializable
data class MusicTrack(
    val id: String = UUID.randomUUID().toString(),
    /** Where the clip starts on the timeline (output time). */
    val offsetMs: Long = 0,
    /** Length on the timeline; null = until the video ends (loop) or the end of the trimmed track. */
    val lengthMs: Long? = null,
    /** Built-in track id (see MusicLibrary) or null for a file the user imported. */
    val libraryId: String? = null,
    val title: String,
    /** Rendered/imported WAV in the project folder. */
    val fileName: String,
    val trackDurationMs: Long,
    /** Trim: where inside the track playback starts. */
    val startInTrackMs: Long = 0,
    /** Trim: where inside the track it ends (null = end of track). */
    val endInTrackMs: Long? = null,
    /** Repeat the trimmed part until the video ends. */
    val loop: Boolean = true,
    /** 0..2 (200% = twice as loud; a soft limiter stops clipping). */
    val volume: Float = 0.5f,
    /** Lower the music while anyone speaks (voiceover or speech in the original video). */
    val autoDuck: Boolean = true,
    val duckLevel: Float = 0.3f,
    val fadeOutMs: Long = 1500,
)

@Serializable
data class ColorFilters(
    val brightness: Float = 0f, val contrast: Float = 0f, val saturation: Float = 0f,
    /** Video enhance 0..1: sharpen (unsharp mask), denoise (edge-aware smoothing), low light (shadow lift). */
    val sharpen: Float = 0f, val denoise: Float = 0f, val lowLight: Float = 0f,
) {
    val enhanced: Boolean get() = sharpen > 0f || denoise > 0f || lowLight > 0f
}

@Serializable
data class MotionEffects(
    val fadeIn: Boolean = false,
    val fadeOut: Boolean = false,
    val slowZoom: Boolean = false,
    /** Short dissolve at every cut so a jump in the middle of motion doesn't read as a glitch. */
    val smoothCuts: Boolean = true,
)
