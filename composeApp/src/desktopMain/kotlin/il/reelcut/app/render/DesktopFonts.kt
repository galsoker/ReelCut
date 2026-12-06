package il.reelcut.app.render

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver

actual fun fontFromBytes(id: String, bytes: ByteArray, weight: FontWeight): Font =
    androidx.compose.ui.text.platform.Font(identity = id, data = bytes, weight = weight)

actual fun platformFontResolver(): FontFamily.Resolver = createFontFamilyResolver()
