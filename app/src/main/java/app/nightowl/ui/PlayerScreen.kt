package app.nightowl.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Library
import app.nightowl.core.model.BookContent
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.wear.WearSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PlayerScreen(nav: NavController, id: String) {
    val ctx = LocalContext.current
    val books by Library.books.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == id }
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    var showSleep by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showList by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(id) { if (PlaybackHub.currentBookId != id) PlaybackHub.open(id) }
    if (book == null) { Text("Book not found"); return }
    val mine = now.bookId == id

    var pairMenu by remember { mutableStateOf(false) }
    var pairDialog by remember { mutableStateOf(0) } // 0 none, 1 switch, 2 pick
    if (pairDialog != 0) PairDialog(nav, book, forcePick = pairDialog == 2) { pairDialog = 0 }
    Scaffold(topBar = {
        TopAppBar(
            title = {
                val speaker by PlaybackHub.remoteName.collectAsStateWithLifecycle()
                Text(speaker?.let { "On $it" } ?: "Now listening", maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                app.nightowl.cast.CastButton()
                androidx.compose.foundation.layout.Box {
                    IconButton(onClick = { if (book.companionId != null) pairMenu = true else pairDialog = 2 }) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, pairLabel(book))
                    }
                    androidx.compose.material3.DropdownMenu(pairMenu, { pairMenu = false }) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text(pairLabel(book)) }, onClick = { pairMenu = false; pairDialog = 1 })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Change pairing…") }, onClick = { pairMenu = false; pairDialog = 2 })
                    }
                }
                IconButton(onClick = { WearSync.sendToWatch(ctx, book) }) { Icon(Icons.Default.Watch, "Send to watch") }
                IconButton(onClick = { showList = true }) { Icon(Icons.AutoMirrored.Filled.List, "Chapters") }
            },
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(8.dp))
            CoverImage(book.coverPath, book.title, Modifier.fillMaxWidth(0.78f).aspectRatio(1f))
            Spacer(Modifier.height(20.dp))
            Text(book.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(book.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Text(if (mine) now.chapterTitle else "", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (mine && now.chapterCount > 1) "Part ${now.chapterIndex + 1} of ${now.chapterCount}" else "",
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            val dur = if (mine) now.durationMs else 0L
            val pos = if (mine) now.positionMs else book.position.positionMs
            Slider(
                value = if (dragging) dragPos else if (dur > 0) pos.toFloat() / dur else 0f,
                onValueChange = { dragging = true; dragPos = it },
                onValueChangeFinished = { dragging = false; if (dur > 0) PlaybackHub.seekTo((dragPos * dur).toLong()) },
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatMs(if (dragging) (dragPos * dur).toLong() else pos), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                Text("-" + formatMs(dur - pos), style = MaterialTheme.typography.bodySmall)
            }
            if (book.kind == app.nightowl.core.model.BookKind.AUDIO && book.totalDurationMs > 0) {
                val left = ((1f - (if (mine) now.progress else book.progress)) * book.totalDurationMs / (if (mine) now.speed else 1f)).toLong()
                Text("${((if (mine) now.progress else book.progress) * 100).toInt()}% · ${formatMs(left)} left in book",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { PlaybackHub.previousChapter() }) { Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(30.dp)) }
                IconButton(onClick = { PlaybackHub.skipBack() }) { Icon(Icons.Default.Replay10, "Back", Modifier.size(34.dp)) }
                FilledIconButton(onClick = { if (!mine) PlaybackHub.open(id, autoplay = true) else PlaybackHub.toggle() },
                    modifier = Modifier.size(76.dp), shape = CircleShape) {
                    Icon(if (mine && now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play", Modifier.size(44.dp))
                }
                IconButton(onClick = { PlaybackHub.skipForward() }) { Icon(Icons.Default.Forward30, "Forward", Modifier.size(34.dp)) }
                IconButton(onClick = { PlaybackHub.nextChapter() }) { Icon(Icons.Default.SkipNext, "Next", Modifier.size(30.dp)) }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { showSpeed = true }) {
                    Icon(Icons.Default.Speed, null); Text(" ${"%.2f".format(if (mine) now.speed else 1f)}×")
                }
                TextButton(onClick = { showSleep = true }) {
                    Icon(Icons.Default.Bedtime, null, tint = if (sleep.active) MoonGold else MaterialTheme.colorScheme.primary)
                    Text(if (!sleep.active) " Sleep" else if (sleep.endOfChapter) " End of part" else " " + formatMs(sleep.remainingMs))
                }
                TextButton(onClick = { PlaybackHub.addBookmark(); UiEvents.snackbar.tryEmit("Bookmark added") }) {
                    Icon(Icons.Default.BookmarkAdd, null); Text(" Mark")
                }
            }
        }
    }
    if (showSleep) SleepTimerSheet { showSleep = false }
    if (showSpeed) SpeedSheet(now.speed) { showSpeed = false }
    if (showList) TrackSheet(id) { showList = false }
}

@Composable
private fun TrackSheet(id: String, onDismiss: () -> Unit) {
    val books by Library.books.collectAsStateWithLifecycle()
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == id } ?: return
    var tab by remember { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Parts (${book.tracks.size})") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Bookmarks (${book.bookmarks.size})") })
        }
        LazyColumn(Modifier.fillMaxWidth().height(520.dp)) {
            if (tab == 0) itemsIndexed(book.tracks) { i, t ->
                ListItem(
                    headlineContent = { Text(t.title, fontWeight = if (now.bookId == id && now.chapterIndex == i) FontWeight.Bold else FontWeight.Normal) },
                    supportingContent = { Text(formatMs(t.durationMs)) },
                    leadingContent = { Text("${i + 1}") },
                    modifier = Modifier.clickable { PlaybackHub.seekChapter(i); PlaybackHub.play(); onDismiss() },
                )
            } else itemsIndexed(book.bookmarks.sortedByDescending { it.createdAt }) { _, bm ->
                ListItem(
                    headlineContent = { Text(bm.label) },
                    supportingContent = { Text("${book.tracks.getOrNull(bm.position.chapter)?.title ?: ""} · ${formatMs(bm.position.positionMs)}") },
                    trailingContent = {
                        IconButton(onClick = { Library.update(id) { b -> b.copy(bookmarks = b.bookmarks.filterNot { it.id == bm.id }) } }) { Text("✕") }
                    },
                    modifier = Modifier.clickable { PlaybackHub.jumpToBookmark(bm); onDismiss() },
                )
                HorizontalDivider()
            }
        }
    }
}

// ============================================================================ comics

@Composable
fun ComicScreen(nav: NavController, id: String) {
    val book = Library.get(id)
    val content by produceState<BookContent?>(null, id) { value = withContext(Dispatchers.IO) { Library.loadContent(id) } }
    val pages = content?.pages ?: emptyList()
    if (book == null || pages.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Opening…") }; return }
    PagedImages(nav, book.title, pages.size, book.position.chapter, load = { i -> decodePage(pages[i]) }) { p ->
        Library.update(id) { it.copy(position = it.position.copy(chapter = p), progress = (p + 1f) / pages.size,
            finished = it.finished || p == pages.size - 1, lastOpenedAt = System.currentTimeMillis()) }
    }
}

private suspend fun decodePage(path: String): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var sample = 1
        while (o.outHeight / sample > 3000 || o.outWidth / sample > 2000) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

/** Full-screen pages (comics, PDF pages): swipe or tap the sides to turn, tap the middle for controls, pinch to zoom. */
@Composable
fun PagedImages(nav: NavController, title: String, count: Int, start: Int, load: suspend (Int) -> Bitmap?, onPage: (Int) -> Unit) {
    val pages = List(count) { it }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (count - 1).coerceAtLeast(0))) { count }
    var controls by remember { mutableStateOf(true) }
    var rtl by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage) { onPage(pager.currentPage) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(2500); controls = false }
    fun go(delta: Int) {
        val t = (pager.currentPage + delta).coerceIn(0, pages.size - 1)
        if (t != pager.currentPage) scope.launch { pager.animateScrollToPage(t) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalLayoutDirection provides
                if (rtl) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr
        ) {
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { i ->
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                ) {
                    ComicPage(i, load, onTapZone = { zone ->
                        when (zone) {
                            0 -> go(if (rtl) 1 else -1)
                            2 -> go(if (rtl) -1 else 1)
                            else -> controls = !controls
                        }
                    })
                }
            }
        }
        if (controls) {
            Row(Modifier.fillMaxWidth().align(Alignment.TopStart).background(Color(0xCC000000)).statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Text(title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = { rtl = !rtl }) {
                    Text(if (rtl) "Right to left" else "Left to right", color = MoonGold)
                }
            }
            Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter).background(Color(0xCC000000)).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)) {
                var drag by remember(pager.currentPage) { mutableFloatStateOf(pager.currentPage.toFloat()) }
                Text("Page ${drag.toInt() + 1} of ${pages.size}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                if (pages.size > 1) Slider(value = drag, onValueChange = { drag = it },
                    onValueChangeFinished = { scope.launch { pager.scrollToPage(drag.toInt()) } },
                    valueRange = 0f..(pages.size - 1).toFloat())
                Text("Swipe or tap the sides to turn pages · tap the middle for controls · pinch or double-tap to zoom",
                    color = Color(0xAAFFFFFF), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Text("${pager.currentPage + 1} / ${pages.size}", color = Color.White, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(8.dp)
                    .background(Color(0x88000000)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
    }
}

/**
 * One comic page. One finger swipes go to the pager (turn the page) unless zoomed in;
 * two fingers zoom; taps on the left/middle/right third are reported as zones 0/1/2.
 */
@Composable
private fun ComicPage(index: Int, load: suspend (Int) -> Bitmap?, onTapZone: (Int) -> Unit) {
    val bmp by produceState<Bitmap?>(null, index) { value = load(index) }
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    val b = bmp
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        val fingers = ev.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1.01f) {
                            val zoom = ev.calculateZoom()
                            val pan = ev.calculatePan()
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            if (scale > 1.01f) {
                                val maxX = size.width * (scale - 1) / 2; val maxY = size.height * (scale - 1) / 2
                                ox = (ox + pan.x).coerceIn(-maxX, maxX); oy = (oy + pan.y).coerceIn(-maxY, maxY)
                            } else { scale = 1f; ox = 0f; oy = 0f }
                            ev.changes.forEach { if (it.position != it.previousPosition) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { o -> onTapZone(when { o.x < size.width / 3f -> 0; o.x > size.width * 2 / 3f -> 2; else -> 1 }) },
                    onDoubleTap = { o ->
                        if (scale > 1.01f) { scale = 1f; ox = 0f; oy = 0f }
                        else { scale = 2.5f; ox = (size.width / 2f - o.x) * 1.5f; oy = (size.height / 2f - o.y) * 1.5f }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (b == null) androidx.compose.material3.CircularProgressIndicator(color = Color.White)
        else Image(
            b.asImageBitmap(), null,
            Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = ox; translationY = oy },
            contentScale = ContentScale.Fit,
        )
    }
}

// ============================================================================ PDF page view

@Composable
fun PdfPagesScreen(nav: NavController, id: String) {
    val file = File(Library.bookDir(id), "book.pdf")
    val holder = remember(id) { PdfHolder(file) }
    androidx.compose.runtime.DisposableEffect(id) { onDispose { holder.close() } }
    val book = Library.get(id)
    if (holder.count == 0) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Couldn't open the PDF") }; return }
    val start = remember(id) { ((book?.progress ?: 0f) * holder.count).toInt() }
    PagedImages(nav, book?.title ?: "PDF", holder.count, start, load = { i -> holder.render(i, 1600) }) { }
}

private class PdfHolder(file: File) {
    private val lock = Mutex()
    private val pfd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    private val renderer = pfd?.let { runCatching { PdfRenderer(it) }.getOrNull() }
    val count: Int = renderer?.pageCount ?: 0

    suspend fun render(i: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            val r = renderer ?: return@withLock null
            runCatching {
                r.openPage(i).use { p ->
                    val h = (width.toFloat() * p.height / p.width).toInt()
                    Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(AColor.WHITE)
                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }.getOrNull()
        }
    }

    fun close() { runCatching { renderer?.close(); pfd?.close() } }
}
