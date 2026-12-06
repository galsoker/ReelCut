package il.reelcut.app.render

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import il.reelcut.app.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi
import java.util.concurrent.ConcurrentHashMap

/** Creates a Compose Font from raw TTF bytes (platform-specific). */
expect fun fontFromBytes(id: String, bytes: ByteArray, weight: FontWeight): Font

/** The platform's font resolver, for measuring text outside composition (export). */
expect fun platformFontResolver(): FontFamily.Resolver

/**
 * Built-in fonts, shared by both platforms (composeResources/files/fonts). All include Hebrew and Latin
 * (SIL Open Font License). Heebo/Rubik are static instances cut from the variable fonts, so every weight
 * looks identical on Android, Windows, macOS and Linux.
 */
object AppFonts {
    data class FontOption(val id: String, val label: String, val file: String, val weight: Int)

    val options = listOf(
        FontOption("heebo_900", "Heebo עבה", "heebo_900.ttf", 900),
        FontOption("heebo_700", "Heebo", "heebo_700.ttf", 700),
        FontOption("heebo_400", "Heebo רגיל", "heebo_400.ttf", 400),
        FontOption("heebo_300", "Heebo דק", "heebo_300.ttf", 300),
        FontOption("rubik_800", "Rubik", "rubik_800.ttf", 800),
        FontOption("rubik_500", "Rubik רגיל", "rubik_500.ttf", 500),
        FontOption("secular_one", "Secular One", "secular_one.ttf", 400),
        FontOption("varela_round", "Varela קליל", "varela_round.ttf", 400),
        FontOption("karantina", "Karantina כותרת", "karantina_bold.ttf", 700),
        FontOption("amatic", "Amatic כתב יד", "amatic_sc_bold.ttf", 700),
    )

    /** Font ids used by drafts made with version 1. */
    private val aliases = mapOf(
        "heebo_black" to "heebo_900", "heebo_bold" to "heebo_700", "heebo_light" to "heebo_300",
        "rubik_bold" to "rubik_800", "rubik_medium" to "rubik_500",
    )

    private val families = ConcurrentHashMap<String, FontFamily>()
    @Volatile var loaded = false
        private set

    fun option(id: String): FontOption {
        val real = aliases[id] ?: id
        return options.firstOrNull { it.id == real } ?: options.first()
    }

    @OptIn(ExperimentalResourceApi::class)
    suspend fun load() {
        if (loaded) return
        for (o in options) {
            val bytes = Res.readBytes("files/fonts/${o.file}")
            families[o.id] = FontFamily(fontFromBytes(o.id, bytes, FontWeight(o.weight)))
        }
        loaded = true
    }

    fun family(id: String): FontFamily = families[option(id).id] ?: FontFamily.Default
    fun weight(id: String): FontWeight = FontWeight(option(id).weight)
}
