package app.nightowl.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.R
import app.nightowl.core.data.Prefs

val NightIndigo = Color(0xFF8C9EFF)
val MoonGold = Color(0xFFF5D98B)

// Bundled fonts (SIL Open Font License, see /licenses/fonts in the source)
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun family(res: Int, vararg weights: Int) = FontFamily(weights.map {
    Font(res, FontWeight(it), variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(
        androidx.compose.ui.text.font.FontVariation.weight(it)))
})
val Cormorant = family(R.font.cormorant, 400, 500, 600, 700)
val NewsreaderFont = family(R.font.newsreader, 400, 500, 600, 700)
val ManropeFont = family(R.font.manrope, 400, 500, 600, 700, 800)
val SourceSans = family(R.font.sourcesans, 400, 500, 600, 700)
val InterFont = family(R.font.inter, 400, 500, 600, 700)

/** Reader page colours for each theme. */
data class PageColors(val bg: Color, val text: Color, val highlight: Color, val word: Color)

/** One of the app's looks. "classic" uses the phone's own colours (Material You). */
data class AppStyle(
    val id: String,
    val name: String,
    val blurb: String,
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val card2: Color,
    val outline: Color,
    val text: Color,
    val dim: Color,
    val primary: Color,
    val onPrimary: Color,
    val accent: Color,
    val display: FontFamily,
    val body: FontFamily,
    val serif: FontFamily,
    val displayWeight: FontWeight,
    val radius: Dp,
    val page: PageColors,
)

val Styles = listOf(
    AppStyle(
        id = "midnight", name = "Midnight Velvet", blurb = "Night blue and soft gold, elegant serif titles",
        dark = true, bg = Color(0xFF0B0D17), card = Color(0xFF151933), card2 = Color(0xFF1C2040), outline = Color(0xFF2B2F45),
        text = Color(0xFFECE9F5), dim = Color(0xFF9B97B5), primary = Color(0xFFE8C979), onPrimary = Color(0xFF14121F),
        accent = Color(0xFFE8C979), display = Cormorant, body = InterFont, serif = Cormorant,
        displayWeight = FontWeight.SemiBold, radius = 20.dp,
        page = PageColors(Color(0xFF0E1020), Color(0xFFDAD6EA), Color(0x40E8C979), Color(0xA0E8C979)),
    ),
    AppStyle(
        id = "paper", name = "Paper & Ink", blurb = "Warm paper, book-style type, calm green",
        dark = false, bg = Color(0xFFF6F1E7), card = Color(0xFFEFE7D8), card2 = Color(0xFFE9E0CF), outline = Color(0xFFE2D9C8),
        text = Color(0xFF1F1B16), dim = Color(0xFF6B6257), primary = Color(0xFF1F1B16), onPrimary = Color(0xFFF6F1E7),
        accent = Color(0xFF2F5D50), display = NewsreaderFont, body = SourceSans, serif = NewsreaderFont,
        displayWeight = FontWeight.Medium, radius = 8.dp,
        page = PageColors(Color(0xFFF6F1E7), Color(0xFF2B251E), Color(0x262F5D50), Color(0xFF2F5D50)),
    ),
    AppStyle(
        id = "dusk", name = "Dusk", blurb = "Bold and modern, big rounded cards",
        dark = true, bg = Color(0xFF141416), card = Color(0xFF222226), card2 = Color(0xFF2A2A30), outline = Color(0xFF33333A),
        text = Color(0xFFF2F2F4), dim = Color(0xFFA0A0A8), primary = Color(0xFFFFB38A), onPrimary = Color(0xFF141416),
        accent = Color(0xFFFFB38A), display = ManropeFont, body = ManropeFont, serif = NewsreaderFont,
        displayWeight = FontWeight.ExtraBold, radius = 24.dp,
        page = PageColors(Color(0xFF17171A), Color(0xFFE4E4E8), Color(0x40FFB38A), Color(0xA0FFB38A)),
    ),
)

fun styleFor(id: String): AppStyle? = Styles.firstOrNull { it.id == id }

fun pageColors(theme: String, systemDark: Boolean, styleId: String = Prefs.current.appStyle): PageColors = when (theme) {
    "light" -> PageColors(Color(0xFFFFFFFF), Color(0xFF1B1B1F), Color(0x553D5AFE), Color(0xAA3D5AFE))
    "sepia" -> PageColors(Color(0xFFF4ECD8), Color(0xFF5B4636), Color(0x55C08A3E), Color(0xAAC08A3E))
    "dark" -> PageColors(Color(0xFF1C1D22), Color(0xFFDCDCE0), Color(0x558C9EFF), Color(0xAA8C9EFF))
    "black" -> PageColors(Color(0xFF000000), Color(0xFFB8B8BC), Color(0x448C9EFF), Color(0x998C9EFF))
    else -> styleFor(styleId)?.page ?: if (systemDark) pageColors("dark", true, "classic") else pageColors("light", false, "classic")
}

/** The serif / sans families the reader uses, matched to the current look. */
fun readerSerif(styleId: String): FontFamily = styleFor(styleId)?.serif ?: FontFamily.Serif
fun readerSans(styleId: String): FontFamily = styleFor(styleId)?.body ?: FontFamily.SansSerif

private fun scheme(st: AppStyle): ColorScheme {
    val base = if (st.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = st.primary, onPrimary = st.onPrimary,
        primaryContainer = st.card2, onPrimaryContainer = st.text,
        secondary = st.accent, onSecondary = st.onPrimary,
        secondaryContainer = st.card2, onSecondaryContainer = st.text,
        tertiary = st.accent,
        background = st.bg, onBackground = st.text,
        surface = st.bg, onSurface = st.text,
        surfaceVariant = st.card, onSurfaceVariant = st.dim,
        surfaceContainerLowest = st.bg, surfaceContainerLow = st.card,
        surfaceContainer = st.card, surfaceContainerHigh = st.card2, surfaceContainerHighest = st.card2,
        surfaceTint = Color.Transparent,
        outline = st.outline, outlineVariant = st.outline,
        inverseSurface = st.text, inverseOnSurface = st.bg, inversePrimary = st.accent,
    )
}

private fun typography(st: AppStyle): Typography {
    val t = Typography()
    fun d(s: TextStyle) = s.copy(fontFamily = st.display, fontWeight = st.displayWeight)
    fun b(s: TextStyle) = s.copy(fontFamily = st.body)
    return t.copy(
        displayLarge = d(t.displayLarge), displayMedium = d(t.displayMedium), displaySmall = d(t.displaySmall),
        headlineLarge = d(t.headlineLarge), headlineMedium = d(t.headlineMedium), headlineSmall = d(t.headlineSmall),
        titleLarge = d(t.titleLarge),
        titleMedium = b(t.titleMedium), titleSmall = b(t.titleSmall),
        bodyLarge = b(t.bodyLarge), bodyMedium = b(t.bodyMedium), bodySmall = b(t.bodySmall),
        labelLarge = b(t.labelLarge), labelMedium = b(t.labelMedium), labelSmall = b(t.labelSmall),
    )
}

private fun shapes(r: Dp) = Shapes(
    extraSmall = RoundedCornerShape(r / 4), small = RoundedCornerShape(r / 2), medium = RoundedCornerShape(r * 0.75f),
    large = RoundedCornerShape(r), extraLarge = RoundedCornerShape(r * 1.4f),
)

@Composable
fun NightTheme(content: @Composable () -> Unit) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val st = styleFor(s.appStyle)
    if (st != null) {
        MaterialTheme(colorScheme = scheme(st), typography = typography(st), shapes = shapes(st.radius), content = content)
        return
    }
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

/** Reader fonts: the look's own serif/sans, the bundled book fonts, and the system ones. */
val ReaderFonts = listOf(
    "serif" to "Book serif", "sans" to "Clean sans", "cormorant" to "Cormorant", "newsreader" to "Newsreader",
    "sourcesans" to "Source Sans", "manrope" to "Manrope", "inter" to "Inter", "mono" to "Mono", "cursive" to "Script",
)

fun readerFont(id: String, styleId: String): FontFamily = when (id) {
    "sans" -> readerSans(styleId)
    "cormorant" -> Cormorant
    "newsreader" -> NewsreaderFont
    "sourcesans" -> SourceSans
    "manrope" -> ManropeFont
    "inter" -> InterFont
    "mono" -> FontFamily.Monospace
    "cursive" -> FontFamily.Cursive
    else -> readerSerif(styleId)
}

/** Page colours with the reader's own colour choices applied on top of the theme. */
fun readerColors(s: app.nightowl.core.data.Settings, systemDark: Boolean): PageColors {
    val base = pageColors(s.theme, systemDark, s.appStyle)
    val hl = if (s.customHighlight != 0L) Color(s.customHighlight.toInt()) else null
    return base.copy(
        bg = if (s.customBg != 0L) Color(s.customBg.toInt()) else base.bg,
        text = if (s.customText != 0L) Color(s.customText.toInt()) else base.text,
        highlight = hl?.copy(alpha = 0.30f) ?: base.highlight,
        word = hl?.copy(alpha = 0.70f) ?: base.word,
    )
}
