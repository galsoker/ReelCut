package il.reelcut.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import il.reelcut.app.render.AppFonts

// Light palette: sky blue (תכלת), white and black.
val Accent = Color(0xFF0284C7)       // sky blue, white text on it reads well
val Accent2 = Color(0xFF111111)      // black for secondary actions
val AccentSoft = Color(0xFFE0F2FE)   // pale sky for selected / highlighted areas
val Bg = Color(0xFFFFFFFF)
val Surface1 = Color(0xFFF5F9FC)
val Surface2 = Color(0xFFE8F4FB)
val Line = Color(0xFFB8C7D3)
val Ink = Color(0xFF0B0B0C)
val TextDim = Color(0xFF55606B)
val Green = Color(0xFF16A34A)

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
        colorScheme = lightColorScheme(
            primary = Accent, onPrimary = Color.White, secondary = Accent2, onSecondary = Color.White,
            primaryContainer = AccentSoft, onPrimaryContainer = Ink, secondaryContainer = AccentSoft, onSecondaryContainer = Ink,
            background = Bg, onBackground = Ink,
            surface = Bg, surfaceVariant = Surface2, onSurface = Ink, onSurfaceVariant = TextDim,
            surfaceContainer = Surface1, surfaceContainerHigh = Surface2, surfaceContainerHighest = Surface2,
            surfaceContainerLow = Surface1, surfaceContainerLowest = Bg, outline = Line, outlineVariant = Line,
            inverseSurface = Ink, inverseOnSurface = Color.White, inversePrimary = AccentSoft, tertiary = Ink, onTertiary = Color.White,
        ),
        typography = typography(),
    ) {
        // Hebrew UI: right-to-left everywhere (timelines switch back to left-to-right for time).
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
    }
}
