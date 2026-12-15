package app.nightowl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.nightowl.core.playback.TtsCursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A piece of one paragraph shown on one page ([start]..[end] are offsets in the paragraph). */
data class Frag(val para: Int, val start: Int, val end: Int, val heading: Boolean)

/** Where the paged reader should open: a paragraph + offset, or the chapter's last page. */
data class PageTarget(val para: Int, val offset: Int = 0, val atEnd: Boolean = false)

/** The reader's text style from the reading settings ([continuation] = a paragraph's later piece: no indent). */
fun readerTextStyle(s: app.nightowl.core.data.Settings, family: FontFamily, heading: Boolean, continuation: Boolean = false): TextStyle =
    TextStyle(
        fontFamily = family,
        fontSize = (if (heading) s.fontSize + 6 else s.fontSize).sp,
        fontWeight = if (heading) FontWeight.Bold else if (s.boldText) FontWeight.SemiBold else FontWeight.Normal,
        lineHeight = s.lineHeight.em,
        letterSpacing = s.letterSpacing.em,
        textAlign = if (s.justify && !heading) TextAlign.Justify else TextAlign.Start,
        textIndent = if (s.indent && !heading && !continuation) androidx.compose.ui.text.style.TextIndent(firstLine = 1.6.em) else null,
        hyphens = if (s.hyphenate) androidx.compose.ui.text.style.Hyphens.Auto else androidx.compose.ui.text.style.Hyphens.None,
    )

/** Paragraph text with the spoken sentence and word marked, cut to [from]..[to]. */
fun spokenText(p: String, from: Int, to: Int, cur: TtsCursor?, colors: PageColors): AnnotatedString = buildAnnotatedString {
    val a0 = from.coerceIn(0, p.length); val b0 = to.coerceIn(a0, p.length)
    val text = p.substring(a0, b0)
    append(text)
    if (cur != null && cur.start in 0..p.length && cur.end in cur.start..p.length) {
        val a = (cur.start - a0).coerceIn(0, text.length); val b = (cur.end - a0).coerceIn(0, text.length)
        if (b > a) addStyle(SpanStyle(background = colors.highlight), a, b)
        if (cur.wordStart >= cur.start && cur.wordEnd in cur.wordStart..cur.end) {
            val wa = (cur.wordStart - a0).coerceIn(0, text.length); val wb = (cur.wordEnd - a0).coerceIn(0, text.length)
            if (wb > wa) addStyle(SpanStyle(background = colors.word), wa, wb)
        }
    }
}

private fun paginate(
    measurer: TextMeasurer, paras: List<String>, title: String, base: TextStyle, width: Int, height: Int, padPx: Int, slackPx: Int,
    headingStyle: TextStyle,
): List<List<Frag>> {
    val pages = ArrayList<List<Frag>>()
    var cur = ArrayList<Frag>()
    var y = 0
    val h = height - slackPx
    fun newPage() { if (cur.isNotEmpty()) pages.add(cur); cur = ArrayList(); y = 0 }
    paras.forEachIndexed { i, p ->
        val heading = i == 0 && p == title && p.length < 120
        val lay = measurer.measure(p, if (heading) headingStyle else base, constraints = Constraints(maxWidth = width))
        val full = lay.size.height + padPx * 2
        if (y + full <= h) { cur.add(Frag(i, 0, p.length, heading)); y += full; return@forEachIndexed }
        // split the paragraph at line breaks across pages
        var line = 0
        val lines = lay.lineCount
        while (line < lines) {
            val avail = h - y - padPx * 2
            var last = line - 1
            while (last + 1 < lines && lay.getLineBottom(last + 1) - lay.getLineTop(line) <= avail) last++
            if (last < line) {
                if (cur.isEmpty()) last = line // a single line taller than the page: show it anyway
                else { newPage(); continue }
            }
            val s = lay.getLineStart(line); val e = if (last == lines - 1) p.length else lay.getLineEnd(last)
            cur.add(Frag(i, s, e, heading))
            y += (lay.getLineBottom(last) - lay.getLineTop(line)).toInt() + padPx * 2
            line = last + 1
            if (line < lines) newPage()
        }
    }
    newPage()
    if (pages.isEmpty()) pages.add(emptyList())
    return pages
}

/**
 * One chapter as real pages: swipe or tap the left/right edge to turn, tap the middle for the controls.
 * Turning past the last page moves on to the next chapter (and back again).
 */
@Composable
fun PagedChapter(
    chapterKey: Any,
    paras: List<String>,
    title: String,
    hasPrev: Boolean,
    hasNext: Boolean,
    fontFamily: FontFamily,
    settings: app.nightowl.core.data.Settings,
    colors: PageColors,
    cursor: TtsCursor?,
    follow: Boolean,
    target: PageTarget?,
    anchor: PageTarget,
    turns: SharedFlow<Int>,
    highlightOf: (Int) -> Color?,
    onTargetUsed: () -> Unit,
    onVisible: (para: Int, offset: Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onMiddleTap: () -> Unit,
    onDoubleTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    footer: String,
    menu: @Composable (para: Int) -> Unit,
) {
    val st = settings
    val fontSize = st.fontSize
    val margin = st.margin
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val dir = LocalLayoutDirection.current
    val baseText = LocalTextStyle.current
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.bg)) {
        val footerOn = footer.isNotBlank() || st.footPage
        val wPx = with(density) { (maxWidth - (margin * 2).dp).roundToPx() }.coerceAtLeast(100)
        val hPx = with(density) { (maxHeight - (st.marginV * 2).dp - (if (footerOn) 32.dp else 4.dp)).roundToPx() }.coerceAtLeast(100)
        val padPx = with(density) { (fontSize * st.paraSpacing / 2f).dp.roundToPx() }
        val style = baseText.merge(readerTextStyle(st, fontFamily, false))
        val contStyle = baseText.merge(readerTextStyle(st, fontFamily, false, continuation = true))
        val headingStyle = baseText.merge(readerTextStyle(st, fontFamily, true))
        val laid by produceState<Pair<List<String>, List<List<Frag>>>?>(null, chapterKey, paras, wPx, hPx, style, padPx) {
            value = null
            val snapshot = paras
            value = snapshot to withContext(Dispatchers.Default) {
                paginate(TextMeasurer(resolver, density, dir, 0), snapshot, title, style, wPx, hPx, padPx,
                    with(density) { (fontSize * 0.2f).dp.roundToPx() }, headingStyle)
            }
        }
        val pair = laid
        // only ever draw pages with the text they were laid out from (never a stale page with a new chapter's text)
        if (pair == null || pair.first !== paras) { CircularProgressIndicator(Modifier.align(Alignment.Center)); return@BoxWithConstraints }
        val pg = pair.second
        val texts = pair.first

        // a blank page either side lets you swipe straight into the next or previous chapter
        val lead = if (hasPrev) 1 else 0
        val total = pg.size + lead + (if (hasNext) 1 else 0)
        fun pageOf(para: Int, offset: Int): Int {
            val i = pg.indexOfLast { f -> f.any { it.para < para || (it.para == para && it.start <= offset) } }
            return (if (i < 0) 0 else i) + lead
        }
        // open on the requested spot, or stay where the reader was if the pages were re-laid (font, rotation…)
        val initial = remember(pg) {
            val t = target ?: anchor
            if (t.atEnd) lead + pg.size - 1 else pageOf(t.para, t.offset)
        }
        val pager = rememberPagerState(initialPage = initial) { total }
        val instant = st.pageAnim == "none"
        suspend fun goTo(p: Int) { if (instant) pager.scrollToPage(p) else pager.animateScrollToPage(p) }
        // You turned away from the page being read aloud: stop pulling you back until the voice reaches your page
        // (or you ask to go back), so you can browse, long-press and bookmark while it plays.
        var browsing by remember(pg) { androidx.compose.runtime.mutableStateOf(false) }
        var autoTurn by remember(pg) { androidx.compose.runtime.mutableStateOf(false) }
        val readingPage = cursor?.let { pageOf(it.paragraph, it.start) }
        LaunchedEffect(follow) { if (!follow) browsing = false }
        val scope = rememberCoroutineScope()
        LaunchedEffect(pg) { onTargetUsed() }
        LaunchedEffect(target, pg) {
            val t = target ?: return@LaunchedEffect
            pager.scrollToPage(if (t.atEnd) lead + pg.size - 1 else pageOf(t.para, t.offset)); onTargetUsed()
        }
        LaunchedEffect(pager.settledPage, pg) {
            val p = pager.settledPage
            if (follow && !autoTurn && readingPage != null) browsing = p != readingPage
            autoTurn = false
            when {
                hasPrev && p == 0 -> onPrevChapter()
                hasNext && p == total - 1 -> onNextChapter()
                else -> pg.getOrNull(p - lead)?.firstOrNull()?.let { onVisible(it.para, it.start) }
            }
        }
        LaunchedEffect(cursor?.paragraph, cursor?.start, follow, pg) {
            val c = cursor ?: return@LaunchedEffect
            if (!follow) return@LaunchedEffect
            val want = pageOf(c.paragraph, c.start)
            if (browsing) { if (want == pager.currentPage) browsing = false; return@LaunchedEffect }
            if (want != pager.currentPage) { autoTurn = true; goTo(want) }
        }
        LaunchedEffect(turns, pg) {
            turns.collect { d -> goTo((pager.currentPage + d).coerceIn(0, total - 1)) }
        }
        fun turn(d: Int) = scope.launch { goTo((pager.currentPage + d).coerceIn(0, total - 1)) }
        fun zone(o: Offset, w: Int, h: Int): Int {
            val x = o.x / w; val y = o.y / h
            val z = when (st.tapZones) {
                "sides" -> if (x < 0.28f) -1 else if (x > 0.72f) 1 else 0
                "topbottom" -> if (y < 0.3f) -1 else if (y > 0.7f) 1 else 0
                "anywhere" -> if (x in 0.3f..0.7f && y in 0.3f..0.7f) 0 else 1
                else -> 0
            }
            return if (st.tapSwap) -z else z
        }

        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, userScrollEnabled = st.swipeTurn) { index ->
            val frags = pg.getOrNull(index - lead)
            val fragTops = remember(index) { mutableStateMapOf<Int, Pair<Float, Float>>() }
            fun paraAt(o: Offset): Int? = fragTops.entries.firstOrNull { (_, r) -> o.y >= r.first && o.y <= r.second }?.key
            Box(Modifier.fillMaxSize().pointerInput(frags, st.tapZones, st.tapSwap, st.middleTap, st.doubleTap) {
                detectTapGestures(
                    onTap = { o -> when (val z = zone(o, size.width, size.height)) { 0 -> if (st.middleTap == "menu") onMiddleTap(); else -> turn(z) } },
                    // without a double-tap action, single taps turn pages instantly instead of waiting to see if a second tap comes
                    onDoubleTap = if (st.doubleTap == "read") ({ o: Offset -> paraAt(o)?.let(onDoubleTap); Unit }) else null,
                    onLongPress = { o -> paraAt(o)?.let(onLongPress) },
                )
            }) {
                if (frags == null) {
                    Text(if (index < lead) "‹ Previous chapter" else "Next chapter ›", color = colors.text.copy(alpha = 0.5f),
                        modifier = Modifier.align(Alignment.Center))
                } else {
                    Column(Modifier.fillMaxSize().padding(horizontal = margin.dp, vertical = st.marginV.dp)) {
                        frags.forEach { f ->
                            val p = texts.getOrNull(f.para) ?: return@forEach
                            val hl = highlightOf(f.para)
                            Box {
                                Text(
                                    spokenText(p, f.start, f.end, cursor?.takeIf { it.paragraph == f.para }, colors),
                                    color = colors.text,
                                    style = if (f.heading) headingStyle else if (f.start > 0) contStyle else style,
                                    modifier = Modifier.fillMaxWidth()
                                        .background(hl ?: Color.Transparent)
                                        .onGloballyPositioned { c ->
                                            val top = c.positionInParent().y + with(density) { st.marginV.dp.toPx() }
                                            fragTops[f.para] = top to top + c.size.height
                                        }
                                        .padding(vertical = with(density) { padPx.toDp() }),
                                )
                                if (index == pager.currentPage) menu(f.para)
                            }
                        }
                    }
                }
            }
        }
        if (browsing && follow && readingPage != null) androidx.compose.material3.FilledTonalButton(
            onClick = { browsing = false; scope.launch { autoTurn = true; goTo(readingPage) } },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
        ) { Text("↩ Back to where it's reading") }
        if (footerOn) Text(
            listOfNotNull(
                if (st.footPage && pager.currentPage in lead until lead + pg.size) "${pager.currentPage - lead + 1} / ${pg.size}" else null,
                footer.ifBlank { null },
            ).joinToString("  ·  "),
            color = colors.text.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp, start = 16.dp, end = 16.dp),
        )
    }
}
