package il.reelcut.app.render

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import il.reelcut.app.android.ReelCutAndroid
import java.io.File

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
actual fun fontFromBytes(id: String, bytes: ByteArray, weight: FontWeight): Font {
    val f = File(ReelCutAndroid.context.cacheDir, "fonts/$id.ttf")
    if (!f.exists() || f.length() != bytes.size.toLong()) { f.parentFile?.mkdirs(); f.writeBytes(bytes) }
    return Font(f, weight)
}

actual fun platformFontResolver(): FontFamily.Resolver = createFontFamilyResolver(ReelCutAndroid.context)
