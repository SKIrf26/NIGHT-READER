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

/** Paragraph text with the spoken sentence and word marked, cut to [from]..[to]. */
fun spokenText(p: String, from: Int, to: Int, cur: TtsCursor?, colors: PageColors): AnnotatedString = buildAnnotatedString {
    val text = p.substring(from, to)
    append(text)
    if (cur != null && cur.start in 0..p.length && cur.end in cur.start..p.length) {
        val a = (cur.start - from).coerceIn(0, text.length); val b = (cur.end - from).coerceIn(0, text.length)
        if (b > a) addStyle(SpanStyle(background = colors.highlight), a, b)
        if (cur.wordStart >= cur.start && cur.wordEnd in cur.wordStart..cur.end) {
            val wa = (cur.wordStart - from).coerceIn(0, text.length); val wb = (cur.wordEnd - from).coerceIn(0, text.length)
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
    fontSize: Int,
    lineHeight: Float,
    justify: Boolean,
    margin: Int,
    colors: PageColors,
    cursor: TtsCursor?,
    follow: Boolean,
    target: PageTarget?,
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
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val dir = LocalLayoutDirection.current
    val baseText = LocalTextStyle.current
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.bg)) {
        val wPx = with(density) { (maxWidth - (margin * 2).dp).roundToPx() }.coerceAtLeast(100)
        val hPx = with(density) { (maxHeight - 56.dp).roundToPx() }.coerceAtLeast(100) // room for the page number
        val padPx = with(density) { (fontSize * 0.45f).dp.roundToPx() }
        val style = baseText.merge(TextStyle(fontFamily = fontFamily, fontSize = fontSize.sp, lineHeight = lineHeight.em,
            textAlign = if (justify) TextAlign.Justify else TextAlign.Start))
        val headingStyle = style.merge(TextStyle(fontSize = (fontSize + 6).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Start))
        val pages by produceState<List<List<Frag>>?>(null, chapterKey, paras, wPx, hPx, style, padPx) {
            value = null
            value = withContext(Dispatchers.Default) {
                paginate(TextMeasurer(resolver, density, dir, 0), paras, title, style, wPx, hPx, padPx,
                    with(density) { (fontSize * 0.2f).dp.roundToPx() }, headingStyle)
            }
        }
        val pg = pages
        if (pg == null) { CircularProgressIndicator(Modifier.align(Alignment.Center)); return@BoxWithConstraints }

        // a blank page either side lets you swipe straight into the next or previous chapter
        val lead = if (hasPrev) 1 else 0
        val total = pg.size + lead + (if (hasNext) 1 else 0)
        fun pageOf(para: Int, offset: Int): Int {
            val i = pg.indexOfLast { f -> f.any { it.para < para || (it.para == para && it.start <= offset) } }
            return (if (i < 0) 0 else i) + lead
        }
        val initial = remember(pg) {
            val t = target
            when { t == null -> lead; t.atEnd -> lead + pg.size - 1; else -> pageOf(t.para, t.offset) }
        }
        val pager = rememberPagerState(initialPage = initial) { total }
        val scope = rememberCoroutineScope()
        LaunchedEffect(pg) { onTargetUsed() }
        LaunchedEffect(target, pg) {
            val t = target ?: return@LaunchedEffect
            pager.scrollToPage(if (t.atEnd) lead + pg.size - 1 else pageOf(t.para, t.offset)); onTargetUsed()
        }
        LaunchedEffect(pager.settledPage, pg) {
            val p = pager.settledPage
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
            if (want != pager.currentPage) pager.animateScrollToPage(want)
        }
        LaunchedEffect(turns, pg) {
            turns.collect { d -> pager.animateScrollToPage((pager.currentPage + d).coerceIn(0, total - 1)) }
        }
        fun turn(d: Int) = scope.launch { pager.animateScrollToPage((pager.currentPage + d).coerceIn(0, total - 1)) }

        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { index ->
            val frags = pg.getOrNull(index - lead)
            val fragTops = remember(index) { mutableStateMapOf<Int, Pair<Float, Float>>() }
            fun paraAt(o: Offset): Int? = fragTops.entries.firstOrNull { (_, r) -> o.y >= r.first && o.y <= r.second }?.key
            Box(Modifier.fillMaxSize().pointerInput(frags) {
                detectTapGestures(
                    onTap = { o -> when { o.x < size.width * 0.28f -> turn(-1); o.x > size.width * 0.72f -> turn(1); else -> onMiddleTap() } },
                    onDoubleTap = { o -> paraAt(o)?.let(onDoubleTap) },
                    onLongPress = { o -> paraAt(o)?.let(onLongPress) },
                )
            }) {
                if (frags == null) {
                    Text(if (index < lead) "‹ Previous chapter" else "Next chapter ›", color = colors.text.copy(alpha = 0.5f),
                        modifier = Modifier.align(Alignment.Center))
                } else {
                    Column(Modifier.fillMaxSize().padding(horizontal = margin.dp, vertical = 16.dp)) {
                        frags.forEach { f ->
                            val p = paras[f.para]
                            val hl = highlightOf(f.para)
                            Box {
                                Text(
                                    spokenText(p, f.start, f.end, cursor?.takeIf { it.paragraph == f.para }, colors),
                                    color = colors.text,
                                    style = if (f.heading) headingStyle else style,
                                    modifier = Modifier.fillMaxWidth()
                                        .background(hl ?: Color.Transparent)
                                        .onGloballyPositioned { c ->
                                            val top = c.positionInParent().y + with(density) { 16.dp.toPx() }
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
        Text(
            if (pager.currentPage in lead until lead + pg.size) "${pager.currentPage - lead + 1} / ${pg.size}  ·  $footer" else footer,
            color = colors.text.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
        )
    }
}
