package app.nightowl.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Prefs

val NightIndigo = Color(0xFF8C9EFF)
val MoonGold = Color(0xFFF5D98B)

/** Reader page colours for each theme. */
data class PageColors(val bg: Color, val text: Color, val highlight: Color, val word: Color)

fun pageColors(theme: String, systemDark: Boolean): PageColors = when (theme) {
    "light" -> PageColors(Color(0xFFFFFFFF), Color(0xFF1B1B1F), Color(0x553D5AFE), Color(0xAA3D5AFE))
    "sepia" -> PageColors(Color(0xFFF4ECD8), Color(0xFF5B4636), Color(0x55C08A3E), Color(0xAAC08A3E))
    "dark" -> PageColors(Color(0xFF1C1D22), Color(0xFFDCDCE0), Color(0x558C9EFF), Color(0xAA8C9EFF))
    "black" -> PageColors(Color(0xFF000000), Color(0xFFB8B8BC), Color(0x448C9EFF), Color(0x998C9EFF))
    else -> if (systemDark) pageColors("dark", true) else pageColors("light", false)
}

@Composable
fun NightTheme(content: @Composable () -> Unit) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val sysDark = isSystemInDarkTheme()
    val dark = when (s.theme) { "light", "sepia" -> false; "dark", "black" -> true; else -> sysDark }
    val ctx = LocalContext.current
    var scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = NightIndigo, secondary = MoonGold)
        else -> lightColorScheme(primary = Color(0xFF3D5AFE), secondary = Color(0xFF8D6E00))
    }
    if (s.theme == "black") scheme = scheme.copy(background = Color.Black, surface = Color.Black)
    MaterialTheme(colorScheme = scheme, content = content)
}
