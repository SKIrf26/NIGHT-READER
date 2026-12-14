package app.nightowl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Prefs
import app.nightowl.core.data.Settings

private val textSwatches = listOf(0xFF1B1B1F, 0xFF3B2F25, 0xFF5B4636, 0xFF2F3B30, 0xFF283447, 0xFFDCDCE0, 0xFFB8B8BC, 0xFFE8D9B5, 0xFFF0C987, 0xFF9FD3A8)
private val bgSwatches = listOf(0xFFFFFFFF, 0xFFF4ECD8, 0xFFEDE3C8, 0xFFE6F0E2, 0xFFDCE7F3, 0xFF1C1D22, 0xFF101418, 0xFF000000, 0xFF0E1020, 0xFF1E1A16)
private val hlSwatches = listOf(0xFFE8C979, 0xFFFF8A65, 0xFF8C9EFF, 0xFF66BB6A, 0xFFFF80AB, 0xFF4DD0E1)

/** Everything about how pages look and turn, in one place (Moon+ Reader style). */
@Composable
fun ReadingSettingsScreen(nav: NavController) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    fun set(c: (Settings) -> Settings) = Prefs.update(c)
    val colors = readerColors(s, isSystemInDarkTheme())
    Scaffold(topBar = {
        TopAppBar(title = { Text("Reading settings") },
            navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { TextButton(onClick = { set { d -> resetReading(d) } }) { Text("Reset") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // live preview
            Box(Modifier.fillMaxWidth().height(150.dp).background(colors.bg).padding(horizontal = s.margin.coerceAtMost(40).dp, vertical = 12.dp)) {
                val fam = readerFont(s.fontFamily, s.appStyle)
                Column {
                    Text("The night was quiet and the moon hung low over the hills. Mara opened the old book and began to read, " +
                        "savouring each word, until her eyes grew heavy.",
                        color = colors.text, style = LocalTextStyle.current.merge(readerTextStyle(s, fam, false)), maxLines = 4)
                }
                Text("Preview", color = colors.text.copy(alpha = 0.4f), style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomEnd))
            }
            HorizontalDivider()
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {

                Head("Page turning")
                Choice("Layout", s.pageMode, listOf(true to "Pages", false to "Continuous scroll")) { v -> set { it.copy(pageMode = v) } }
                Choice("Turn animation", s.pageAnim, listOf("slide" to "Slide", "none" to "Instant")) { v -> set { it.copy(pageAnim = v) } }
                Toggle("Swipe to turn pages", s.swipeTurn) { v -> set { it.copy(swipeTurn = v) } }
                Choice("Tap zones", s.tapZones, listOf("sides" to "Left / right", "topbottom" to "Top / bottom",
                    "anywhere" to "Tap anywhere = next", "off" to "Off")) { v -> set { it.copy(tapZones = v) } }
                TapDiagram(s)
                Toggle("Left-handed: swap back and forward zones", s.tapSwap) { v -> set { it.copy(tapSwap = v) } }
                Choice("Tap in the middle", s.middleTap, listOf("menu" to "Show / hide menus", "none" to "Nothing")) { v -> set { it.copy(middleTap = v) } }
                Choice("Double-tap a paragraph", s.doubleTap, listOf("read" to "Read aloud from there", "none" to "Nothing (faster taps)")) { v ->
                    set { it.copy(doubleTap = v) } }
                Note("Long-press a paragraph any time for bookmark, highlight, copy, share and look up.")
                Toggle("Volume keys turn pages", s.volumeKeysTurnPages) { v -> set { it.copy(volumeKeysTurnPages = v) } }
                if (s.volumeKeysTurnPages) Toggle("Reverse volume keys (up = next)", s.volumeKeysReverse) { v -> set { it.copy(volumeKeysReverse = v) } }
                Note("Scroll layout: swipe up and down; tap to show or hide the menus.")

                Head("Screen & menus")
                Toggle("Full screen (hide status and navigation bars)", s.fullScreen) { v -> set { it.copy(fullScreen = v) } }
                Note("Swipe in from the top or bottom edge to see them for a moment.")
                Toggle("Hide menus when I turn a page", s.autoHideMenus) { v -> set { it.copy(autoHideMenus = v) } }
                Toggle("Keep the screen on while reading", s.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
                Toggle("Follow the voice (turn pages while reading aloud)", s.followTts) { v -> set { it.copy(followTts = v) } }
                Choice("Screen rotation", s.orientation, listOf("auto" to "Auto", "portrait" to "Portrait", "landscape" to "Landscape")) { v ->
                    set { it.copy(orientation = v) } }
                Label("Brightness while reading: ${if (s.readerBrightness < 0) "follow the phone" else "${(s.readerBrightness * 100).toInt()}%"}")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(if (s.readerBrightness < 0) 0.5f else s.readerBrightness, { v -> set { it.copy(readerBrightness = v) } },
                        valueRange = 0f..1f, modifier = Modifier.weight(1f))
                    FilterChip(s.readerBrightness < 0, { set { it.copy(readerBrightness = -1f) } }, label = { Text("Auto") })
                }
                Label("Status line at the bottom of the page")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(s.footPage, { set { it.copy(footPage = !it.footPage) } }, label = { Text("Page") })
                    FilterChip(s.footPercent, { set { it.copy(footPercent = !it.footPercent) } }, label = { Text("% of book") })
                    FilterChip(s.footChapter, { set { it.copy(footChapter = !it.footChapter) } }, label = { Text("Chapter") })
                    FilterChip(s.footClock, { set { it.copy(footClock = !it.footClock) } }, label = { Text("Clock") })
                    FilterChip(s.footBattery, { set { it.copy(footBattery = !it.footBattery) } }, label = { Text("Battery") })
                }

                Head("Text")
                Label("Font")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderFonts.forEach { (k, l) -> FilterChip(s.fontFamily == k, { set { it.copy(fontFamily = k) } }, label = { Text(l) }) }
                }
                Slide("Size ${s.fontSize}", s.fontSize.toFloat(), 12f..40f) { v -> set { it.copy(fontSize = v.toInt()) } }
                Toggle("Bold text", s.boldText) { v -> set { it.copy(boldText = v) } }
                Slide("Line spacing ${"%.2f".format(s.lineHeight)}", s.lineHeight, 1.0f..2.4f) { v -> set { it.copy(lineHeight = v) } }
                Slide("Paragraph spacing ${"%.1f".format(s.paraSpacing)}", s.paraSpacing, 0f..2.5f) { v -> set { it.copy(paraSpacing = v) } }
                Slide("Letter spacing ${"%.2f".format(s.letterSpacing)}", s.letterSpacing, -0.03f..0.15f) { v -> set { it.copy(letterSpacing = v) } }
                Toggle("Justify (straight right edge)", s.justify) { v -> set { it.copy(justify = v) } }
                Toggle("Hyphenate long words", s.hyphenate) { v -> set { it.copy(hyphenate = v) } }
                Toggle("Indent the first line of paragraphs", s.indent) { v -> set { it.copy(indent = v) } }
                Slide("Side margins ${s.margin}", s.margin.toFloat(), 0f..72f) { v -> set { it.copy(margin = v.toInt()) } }
                Slide("Top & bottom margins ${s.marginV}", s.marginV.toFloat(), 0f..72f) { v -> set { it.copy(marginV = v.toInt()) } }

                Head("Colours")
                Choice("Theme", s.theme, listOf("system" to "Match app", "light" to "Light", "sepia" to "Sepia", "dark" to "Dark",
                    "black" to "Black")) { v -> set { it.copy(theme = v) } }
                ColorRow("Text colour", s.customText, textSwatches) { v -> set { it.copy(customText = v) } }
                ColorRow("Background", s.customBg, bgSwatches) { v -> set { it.copy(customBg = v) } }
                ColorRow("Read-aloud highlight", s.customHighlight, hlSwatches) { v -> set { it.copy(customHighlight = v) } }
                Note("“Theme” uses its own colours; pick colours here to override them. Tap Theme to start from a preset.")
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

private fun resetReading(d: Settings): Settings {
    val z = Settings()
    return d.copy(pageMode = z.pageMode, pageAnim = z.pageAnim, swipeTurn = z.swipeTurn, tapZones = z.tapZones, tapSwap = z.tapSwap,
        middleTap = z.middleTap, doubleTap = z.doubleTap, volumeKeysReverse = z.volumeKeysReverse, fullScreen = z.fullScreen,
        autoHideMenus = z.autoHideMenus, orientation = z.orientation, readerBrightness = z.readerBrightness, footPage = z.footPage,
        footPercent = z.footPercent, footChapter = z.footChapter, footClock = z.footClock, footBattery = z.footBattery,
        fontFamily = z.fontFamily, fontSize = z.fontSize, boldText = z.boldText, lineHeight = z.lineHeight, paraSpacing = z.paraSpacing,
        letterSpacing = z.letterSpacing, justify = z.justify, hyphenate = z.hyphenate, indent = z.indent, margin = z.margin,
        marginV = z.marginV, theme = z.theme, customText = 0L, customBg = 0L, customHighlight = 0L)
}

/** A phone outline showing what each part of the page does when tapped. */
@Composable
private fun TapDiagram(s: Settings) {
    val back = if (s.tapSwap) "Next" else "Back"; val next = if (s.tapSwap) "Back" else "Next"
    val mid = if (s.middleTap == "menu") "Menus" else "—"
    val zone = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val midC = MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f)
    Box(Modifier.padding(vertical = 8.dp).size(150.dp, 230.dp).border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
        .padding(6.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))) {
        @Composable fun Z(label: String, c: Color, m: Modifier) =
            Box(m.background(c, RoundedCornerShape(6.dp)).padding(2.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        when (s.tapZones) {
            "sides" -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Z(back, zone, Modifier.weight(0.28f).fillMaxHeight()); Z(mid, midC, Modifier.weight(0.44f).fillMaxHeight())
                Z(next, zone, Modifier.weight(0.28f).fillMaxHeight())
            }
            "topbottom" -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Z(back, zone, Modifier.weight(0.3f).fillMaxWidth()); Z(mid, midC, Modifier.weight(0.4f).fillMaxWidth())
                Z(next, zone, Modifier.weight(0.3f).fillMaxWidth())
            }
            "anywhere" -> Box(Modifier.fillMaxSize().background(zone, RoundedCornerShape(6.dp))) {
                Text(next, Modifier.align(Alignment.TopCenter).padding(8.dp), style = MaterialTheme.typography.labelMedium)
                Z(mid, midC, Modifier.align(Alignment.Center).size(56.dp, 90.dp))
            }
            else -> Z("Taps: $mid", midC, Modifier.fillMaxSize())
        }
    }
}

@Composable private fun Head(t: String) {
    HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 8.dp))
    Text(t, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable private fun Label(t: String) = Text(t, Modifier.padding(top = 10.dp, bottom = 4.dp))
@Composable private fun Note(t: String) = Text(t, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))

@Composable private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange)
    }
}

@Composable private fun <T> Choice(label: String, value: T, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    Label(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, l) -> FilterChip(value == v, { onPick(v) }, label = { Text(l) }) }
    }
}

@Composable private fun Slide(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Label(label)
    Slider(value.coerceIn(range.start, range.endInclusive), onChange, valueRange = range)
}

@Composable private fun ColorRow(label: String, value: Long, swatches: List<Long>, onPick: (Long) -> Unit) {
    var hex by remember(value) { mutableStateOf(if (value == 0L) "" else "%06X".format(value.toInt() and 0xFFFFFF)) }
    Label(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        FilterChip(value == 0L, { onPick(0L) }, label = { Text("Theme") })
        swatches.forEach { c ->
            val sel = value.toInt() == c.toInt()
            Box(Modifier.size(34.dp).background(Color(c.toInt()), CircleShape)
                .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                .clickable { onPick(c) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(hex, { t ->
            hex = t.filter { it.isLetterOrDigit() }.take(6).uppercase()
            if (hex.length == 6) hex.toLongOrNull(16)?.let { onPick(0xFF000000L or it) }
        }, label = { Text("Any colour (hex, e.g. 3B2F25)") }, singleLine = true, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        if (value != 0L) Box(Modifier.size(34.dp).background(Color(value.toInt()), CircleShape))
    }
}
