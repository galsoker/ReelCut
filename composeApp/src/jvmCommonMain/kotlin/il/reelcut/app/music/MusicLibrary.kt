package il.reelcut.app.music

import il.reelcut.app.media.WavIO
import il.reelcut.app.model.MusicCategory
import il.reelcut.app.music.MusicSynth.Spec
import il.reelcut.app.music.MusicSynth.Style
import java.io.File

/**
 * The built-in library: 10 original tracks in 5 categories made for UGC and Meta/TikTok ads.
 * License: CC0 1.0 (public domain) – composed by the app's own code, see LICENSES/MUSIC.md.
 */
object MusicLibrary {
    val tracks: List<Spec> = listOf(
        Spec("energetic_rise", "דופק עולה", MusicCategory.ENERGETIC, Style.HOUSE, 124, 57, true, listOf(0, 5, 2, 6), seed = 11),
        Spec("energetic_jump", "קפיצה קדימה", MusicCategory.ENERGETIC, Style.POP, 118, 60, false, listOf(0, 4, 5, 3), seed = 12),
        Spec("modern_lines", "קווים נקיים", MusicCategory.MODERN, Style.MINIMAL, 104, 53, true, listOf(0, 3, 5, 4), seed = 21),
        Spec("modern_studio", "סטודיו לבן", MusicCategory.MODERN, Style.MINIMAL_PIANO, 98, 62, false, listOf(0, 5, 3, 4), seed = 22),
        Spec("calm_morning", "בוקר רך", MusicCategory.CALM, Style.AMBIENT, 72, 64, false, listOf(0, 3, 5, 4), bars = 8, seed = 31),
        Spec("calm_evening", "ערב אלגנטי", MusicCategory.CALM, Style.ELEGANT, 80, 58, false, listOf(0, 5, 1, 4), bars = 12, seed = 32),
        Spec("hype_night", "לילה חשמלי", MusicCategory.HYPE, Style.TRAP, 140, 55, true, listOf(0, 5, 6, 4), seed = 41),
        Spec("hype_high", "אנרגיה גבוהה", MusicCategory.HYPE, Style.FUTURE_BASS, 128, 54, true, listOf(0, 5, 2, 6), seed = 42),
        Spec("acoustic_field", "שביל בשדה", MusicCategory.ACOUSTIC, Style.STRUM, 92, 55, false, listOf(0, 4, 5, 3), bars = 12, seed = 51),
        Spec("acoustic_cafe", "קפה בפינה", MusicCategory.ACOUSTIC, Style.FINGERPICK, 96, 62, false, listOf(0, 3, 4, 0), bars = 12, seed = 52),
    )

    fun byId(id: String) = tracks.firstOrNull { it.id == id }

    /** Renders (once) and caches a track as WAV in [cacheDir]. Takes about a second. */
    fun renderToFile(spec: Spec, cacheDir: File): File {
        val f = File(cacheDir, "music_${spec.id}_v1.wav")
        if (!f.exists() || f.length() < 1000) {
            cacheDir.mkdirs()
            val tmp = File(cacheDir, f.name + ".tmp")
            WavIO.write(tmp, MusicSynth.render(spec), MusicSynth.SR)
            tmp.renameTo(f)
        }
        return f
    }
}
