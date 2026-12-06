package il.reelcut.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import il.reelcut.app.render.AppFonts

val Accent = Color(0xFFFF2D6F)
val Accent2 = Color(0xFF7C4DFF)
val Bg = Color(0xFF0E0E12)
val Surface1 = Color(0xFF17171D)
val Surface2 = Color(0xFF22222B)
val Line = Color(0xFF5A5A66)
val TextDim = Color(0xFFA0A0AE)
val Green = Color(0xFF34C759)

private fun typography(): Typography {
    val base = Typography()
    fun f(id: String): FontFamily = AppFonts.family(id)
    return Typography(
        displaySmall = base.displaySmall.copy(fontFamily = f("heebo_900"), fontWeight = FontWeight.Black),
        headlineSmall = base.headlineSmall.copy(fontFamily = f("heebo_700"), fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontFamily = f("heebo_700"), fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontFamily = f("heebo_700"), fontWeight = FontWeight.Bold),
        titleSmall = base.titleSmall.copy(fontFamily = f("heebo_700"), fontWeight = FontWeight.Bold),
        bodyLarge = base.bodyLarge.copy(fontFamily = f("heebo_400")),
        bodyMedium = base.bodyMedium.copy(fontFamily = f("heebo_400")),
        bodySmall = base.bodySmall.copy(fontFamily = f("heebo_400")),
        labelLarge = base.labelLarge.copy(fontFamily = f("heebo_700"), fontWeight = FontWeight.Bold),
        labelMedium = base.labelMedium.copy(fontFamily = f("heebo_400")),
        labelSmall = base.labelSmall.copy(fontFamily = f("heebo_400"), fontSize = 11.sp),
    )
}

@Composable
fun ReelCutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = Color.White, secondary = Accent2, background = Bg,
            surface = Surface1, surfaceVariant = Surface2, onSurface = Color.White, onSurfaceVariant = TextDim,
            surfaceContainer = Surface1, surfaceContainerHigh = Surface2, surfaceContainerHighest = Surface2,
            surfaceContainerLow = Surface1, outline = Line,
        ),
        typography = typography(),
    ) {
        // Hebrew UI: right-to-left everywhere (timelines switch back to left-to-right for time).
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
    }
}
