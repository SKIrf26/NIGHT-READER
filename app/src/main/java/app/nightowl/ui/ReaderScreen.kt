package app.nightowl.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.GraphicEq
import app.nightowl.gen.AudiobookMaker
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.KeyBus
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.Position
import app.nightowl.core.playback.PlaybackHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val highlightColors = listOf(0x66FFEB3B, 0x6669F0AE, 0x6640C4FF, 0x66FF80AB)

@Composable
fun ReaderScreen(nav: NavController, id: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by Library.books.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == id }
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val cursor by PlaybackHub.cursor.collectAsStateWithLifecycle()
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    val content by produceState<BookContent?>(null, id) { value = withContext(Dispatchers.IO) { Library.loadContent(id) } }

    if (book == null || content == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(if (book == null) "Book not found" else "Opening…") }
        return
    }
    val c = content!!
    val colors = readerColors(s, isSystemInDarkTheme())
    var chapter by remember { mutableIntStateOf(book.position.chapter.coerceIn(0, (c.chapters.size - 1).coerceAtLeast(0))) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = book.position.paragraph + 1)
    var showToc by remember { mutableStateOf(false) }
    var showLook by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var pairDialog by remember { mutableStateOf(0) } // 0 none, 1 switch/pair, 2 pick
    // page-turning mode
    var pageTarget by remember { mutableStateOf<PageTarget?>(PageTarget(book.position.paragraph, book.position.charOffset)) }
    var pagedPara by remember { mutableIntStateOf(book.position.paragraph) }
    var pagedOffset by remember { mutableIntStateOf(book.position.charOffset) }
    val turns = remember { kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4) }
    fun visiblePara() = if (s.pageMode) pagedPara else (listState.firstVisibleItemIndex - 1).coerceAtLeast(0)
    var makeDialog by remember { mutableStateOf(false) }
    val genState by AudiobookMaker.state.collectAsStateWithLifecycle()
    if (makeDialog) MakeAudiobookDialog(book) { makeDialog = false }
    var readAlongDialog by remember { mutableStateOf(false) }
    if (readAlongDialog) ReadAlongDialog(book) { readAlongDialog = false }
    if (pairDialog != 0) PairDialog(nav, book, forcePick = pairDialog == 2) { pairDialog = 0 }
    var paraMenu by remember { mutableStateOf(-1) }
    var chrome by remember { mutableStateOf(true) }
    val isThisBook = now.bookId == id
    val hasPdf = remember(id) { File(Library.bookDir(id), "book.pdf").exists() }

    // Prepare the voice for this book (doesn't start playing)
    LaunchedEffect(id) { if (PlaybackHub.currentBookId != id) PlaybackHub.open(id) }
    LaunchedEffect(id) { app.nightowl.sync.KoSync.pullSoon(id) }

    // Keep screen on while reading, if enabled
    DisposableEffect(s.keepScreenOn) {
        val w = (ctx as? Activity)?.window
        if (s.keepScreenOn) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    DisposableEffect(Unit) { ReaderOnScreen.open = true; onDispose { ReaderOnScreen.open = false } }
    // Full screen, rotation lock and the reader's own brightness
    val activity = ctx as? Activity
    DisposableEffect(s.fullScreen) {
        val w = activity?.window
        val ctl = w?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (s.fullScreen) {
            ctl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { ctl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(s.orientation) {
        activity?.requestedOrientation = when (s.orientation) {
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose { activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(s.readerBrightness) {
        activity?.window?.let { w -> w.attributes = w.attributes.apply {
            screenBrightness = if (s.readerBrightness < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else s.readerBrightness.coerceAtLeast(0.01f) } }
        onDispose { activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } } }
    }
    // status line: clock and battery
    val clock by produceState("", s.footClock) {
        while (s.footClock) {
            value = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
            kotlinx.coroutines.delay(15_000)
        }
    }
    val battery by produceState(0, s.footBattery) {
        while (s.footBattery) {
            value = (ctx.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
                .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            kotlinx.coroutines.delay(60_000)
        }
    }

    // Volume keys page turning
    DisposableEffect(s.volumeKeysTurnPages, s.pageMode, s.volumeKeysReverse) {
        if (s.volumeKeysTurnPages) KeyBus.handler = { key ->
            val fwd = (key == KeyEvent.KEYCODE_VOLUME_DOWN) != s.volumeKeysReverse
            if (s.pageMode) turns.tryEmit(if (fwd) 1 else -1)
            else scope.launch {
                val delta = listState.layoutInfo.viewportSize.height * 0.85f
                listState.animateScrollBy(if (fwd) delta else -delta)
            }
            true
        }
        onDispose { KeyBus.handler = null }
    }

    // Follow the voice: switch chapter and scroll to the spoken paragraph
    LaunchedEffect(cursor?.chapter, cursor?.paragraph, s.followTts) {
        val cur = cursor ?: return@LaunchedEffect
        if (!isThisBook || !s.followTts || !now.isPlaying) return@LaunchedEffect
        if (cur.chapter != chapter) {
            chapter = cur.chapter
            if (s.pageMode) { pageTarget = PageTarget(cur.paragraph, cur.start); return@LaunchedEffect }
        }
        if (s.pageMode) return@LaunchedEffect // the paged view follows the voice itself
        val target = cur.paragraph + 1
        val visible = listState.layoutInfo.visibleItemsInfo
        if (visible.none { it.index == target } || visible.lastOrNull()?.index == target) {
            listState.animateScrollToItem(target, -200)
        }
    }

    // Save the reading position when not listening
    DisposableEffect(id) {
        onDispose {
            if (!(PlaybackHub.now.value.isPlaying && PlaybackHub.currentBookId == id)) {
                val p = if (s.pageMode) Position(chapter = chapter, paragraph = pagedPara, charOffset = pagedOffset)
                        else Position(chapter = chapter, paragraph = (listState.firstVisibleItemIndex - 1).coerceAtLeast(0))
                Library.update(id) { it.copy(position = p) }
            }
        }
    }

    fun goChapter(i: Int, para: Int = 0) {
        chapter = i.coerceIn(0, c.chapters.size - 1)
        if (s.pageMode) { pageTarget = PageTarget(para) } else scope.launch { listState.scrollToItem(para + 1) }
    }

    fun playPause() {
        if (isThisBook && now.isPlaying) { PlaybackHub.pause(); return }
        val cur = cursor
        val first = visiblePara()
        val last = if (s.pageMode) pagedPara + 2 else (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) - 1
        if (isThisBook && cur != null && cur.chapter == chapter && cur.paragraph in first..last) PlaybackHub.play()
        else PlaybackHub.readFrom(chapter, first)
    }

    val fontFamily = readerFont(s.fontFamily, s.appStyle)
    val ch = c.chapters.getOrNull(chapter)

    val paraMenuFor: @Composable (Int) -> Unit = { i ->
        val p = ch?.paragraphs?.getOrNull(i) ?: ""
        val hl = book.bookmarks.lastOrNull { it.highlightColor != 0 && it.position.chapter == chapter && it.position.paragraph == i }
        DropdownMenu(paraMenu == i, { paraMenu = -1 }) {
            DropdownMenuItem(text = { Text("▶  Read aloud from here") }, onClick = { paraMenu = -1; PlaybackHub.readFrom(chapter, i) })
            DropdownMenuItem(text = { Text("Bookmark") }, onClick = {
                paraMenu = -1
                if (PlaybackHub.currentBookId != id) PlaybackHub.open(id)
                PlaybackHub.addBookmark(label = p.take(60), at = Position(chapter, i))
            })
            Row(Modifier.padding(horizontal = 12.dp)) {
                highlightColors.forEach { col ->
                    Box(Modifier.padding(4.dp).size(30.dp).background(Color(col), CircleShape).clickable {
                        paraMenu = -1
                        if (PlaybackHub.currentBookId != id) PlaybackHub.open(id)
                        PlaybackHub.addBookmark(label = p.take(60), highlight = col, at = Position(chapter, i))
                    })
                }
            }
            if (hl != null) DropdownMenuItem(text = { Text("Remove highlight") }, onClick = {
                paraMenu = -1
                Library.update(id) { b -> b.copy(bookmarks = b.bookmarks.filterNot { it.id == hl.id }) }
            })
            DropdownMenuItem(text = { Text("Copy") }, onClick = { paraMenu = -1; copy(ctx, p) })
            DropdownMenuItem(text = { Text("Share") }, onClick = {
                paraMenu = -1
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "$p\n\n— ${book.title}"), "Share"))
            })
            DropdownMenuItem(text = { Text("Translate / look up") }, onClick = {
                paraMenu = -1
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                        .putExtra(Intent.EXTRA_PROCESS_TEXT, p).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true))
                }.onFailure {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://translate.google.com/?text=" + Uri.encode(p.take(1500)))))
                }
            })
        }
    }

    Scaffold(
        containerColor = colors.bg,
        topBar = {
            if (chrome) TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.bg, titleContentColor = colors.text,
                    actionIconContentColor = colors.text, navigationIconContentColor = colors.text),
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(ch?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    CaptionButton()
                    app.nightowl.cast.CastButton()
                    IconButton(onClick = { showToc = true }) { Icon(Icons.AutoMirrored.Filled.List, "Contents") }
                    IconButton(onClick = { showLook = true }) { Icon(Icons.Default.FormatSize, "Appearance") }
                    Box {
                        IconButton(onClick = { more = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(more, { more = false }) {
                            DropdownMenuItem(text = { Text("Add bookmark") }, leadingIcon = { Icon(Icons.Default.BookmarkAdd, null) }, onClick = {
                                more = false
                                if (PlaybackHub.currentBookId != id) PlaybackHub.open(id)
                                PlaybackHub.addBookmark(at = Position(chapter, visiblePara()))
                                UiEvents.snackbar.tryEmit("Bookmark added")
                            })
                            DropdownMenuItem(text = { Text("Search in book") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                                onClick = { more = false; showSearch = true })
                            if (!AudiobookMaker.hasRealNarration(book)) DropdownMenuItem(
                                text = { Text(makeAudiobookLabel(book, genState)) },
                                leadingIcon = { Icon(Icons.Default.GraphicEq, null) },
                                onClick = { more = false; makeDialog = true })
                            readAlongLabel(book, genState)?.let { label ->
                                DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(Icons.Default.RecordVoiceOver, null) },
                                    onClick = { more = false; readAlongDialog = true })
                            }
                            DropdownMenuItem(text = { Text(pairLabel(book)) }, leadingIcon = { Icon(Icons.Default.Headphones, null) },
                                onClick = { more = false; pairDialog = 1 })
                            if (book.companionId != null) DropdownMenuItem(text = { Text("Change audiobook pairing…") },
                                onClick = { more = false; pairDialog = 2 })
                            if (book.hasNarration) DropdownMenuItem(
                                text = { Text(if (book.narrator) "Read live with a voice instead of the recording" else "Play the recording") },
                                leadingIcon = { Icon(Icons.Default.RecordVoiceOver, null) },
                                onClick = {
                                    more = false
                                    if (PlaybackHub.currentBookId != id) PlaybackHub.open(id)
                                    PlaybackHub.setNarrator(!book.narrator)
                                    UiEvents.snackbar.tryEmit(if (!book.narrator) "Playing the recorded narrator" else "Reading with your chosen voice")
                                })
                            DropdownMenuItem(text = { Text("Voice for this book…") }, onClick = { more = false; nav.navigate("voices") })
                            if (hasPdf) DropdownMenuItem(text = { Text("Original PDF pages") }, onClick = { more = false; nav.navigate("pdf/$id") })
                            DropdownMenuItem(text = { Text("Reading settings…") }, onClick = { more = false; nav.navigate("reading") })
                            DropdownMenuItem(text = { Text("Settings") }, onClick = { more = false; nav.navigate("settings") })
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (chrome) Surface(color = colors.bg, tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { PlaybackHub.skipParagraph(-1) }) { Icon(Icons.Default.SkipPrevious, "Previous paragraph", tint = colors.text) }
                        IconButton(onClick = { PlaybackHub.skipBack() }) { Icon(Icons.Default.FastRewind, "Previous sentence", tint = colors.text) }
                        FilledIconButton(onClick = { playPause() }, modifier = Modifier.size(60.dp), shape = CircleShape) {
                            Icon(if (isThisBook && now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Read aloud", Modifier.size(34.dp))
                        }
                        IconButton(onClick = { PlaybackHub.skipForward() }) { Icon(Icons.Default.FastForward, "Next sentence", tint = colors.text) }
                        IconButton(onClick = { PlaybackHub.skipParagraph(1) }) { Icon(Icons.Default.SkipNext, "Next paragraph", tint = colors.text) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        AssistChip(onClick = { showSpeed = true }, label = { Text("${"%.2f".format(now.speed.takeIf { isThisBook } ?: s.speed)}×", color = colors.text) })
                        AssistChip(onClick = { showSleep = true }, leadingIcon = { Icon(Icons.Default.Bedtime, null, tint = if (sleep.active) MoonGold else colors.text) },
                            label = { Text(if (!sleep.active) "Sleep" else if (sleep.endOfChapter) "Chapter end" else formatMs(sleep.remainingMs), color = colors.text) })
                        AssistChip(onClick = { nav.navigate("voices") }, label = { Text("Voice", color = colors.text) })
                        Text("${(book.progress * 100).toInt()}%", color = colors.text, modifier = Modifier.align(Alignment.CenterVertically),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    ) { pad ->
        // pages sit behind the menus, so showing or hiding them never re-flows the text
        if (s.pageMode) Box(Modifier.fillMaxSize().background(colors.bg)
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.systemBars)) {
            PagedChapter(
                chapterKey = chapter, paras = ch?.paragraphs ?: emptyList(), title = ch?.title ?: "",
                hasPrev = chapter > 0, hasNext = chapter < c.chapters.size - 1,
                fontFamily = fontFamily, settings = s,
                colors = colors, cursor = cursor?.takeIf { isThisBook && it.chapter == chapter },
                follow = isThisBook && s.followTts && now.isPlaying,
                target = pageTarget, anchor = PageTarget(pagedPara, pagedOffset), turns = turns,
                highlightOf = { i -> book.bookmarks.lastOrNull { it.highlightColor != 0 && it.position.chapter == chapter && it.position.paragraph == i }?.let { Color(it.highlightColor) } },
                onTargetUsed = { pageTarget = null },
                onVisible = { pp, off ->
                    if (s.autoHideMenus && (pp != pagedPara || off != pagedOffset)) chrome = false
                    pagedPara = pp; pagedOffset = off
                },
                onPrevChapter = { chapter -= 1; pageTarget = PageTarget(0, atEnd = true) },
                onNextChapter = { chapter += 1; pageTarget = PageTarget(0) },
                onMiddleTap = { chrome = !chrome },
                onDoubleTap = { i -> PlaybackHub.readFrom(chapter, i) },
                onLongPress = { i -> paraMenu = i },
                footer = listOfNotNull(
                    if (s.footPercent) "${(book.progress * 100).toInt()}%" else null,
                    if (s.footChapter) ch?.title?.take(40) else null,
                    if (s.footClock) clock else null,
                    if (s.footBattery) "$battery%" else null,
                ).joinToString("  ·  "),
                menu = { i -> paraMenuFor(i) },
            )
        } else LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().background(colors.bg).padding(pad),
            contentPadding = PaddingValues(horizontal = s.margin.dp, vertical = s.marginV.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (chapter > 0) OutlinedButton(onClick = { goChapter(chapter - 1) }) { Text("‹ Previous chapter") } else Spacer(Modifier)
                    Text("${chapter + 1} / ${c.chapters.size}", color = colors.text.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
            val paras = ch?.paragraphs ?: emptyList()
            itemsIndexed(paras) { i, p ->
                val hl = book.bookmarks.lastOrNull { it.highlightColor != 0 && it.position.chapter == chapter && it.position.paragraph == i }
                val cur = cursor?.takeIf { isThisBook && it.chapter == chapter && it.paragraph == i }
                val text = buildAnnotatedString {
                    if (cur != null && cur.start in 0..p.length && cur.end in cur.start..p.length) {
                        append(p.substring(0, cur.start))
                        withStyle(SpanStyle(background = colors.highlight)) {
                            if (cur.wordStart >= cur.start && cur.wordEnd in cur.wordStart..cur.end) {
                                append(p.substring(cur.start, cur.wordStart))
                                withStyle(SpanStyle(background = colors.word)) { append(p.substring(cur.wordStart, cur.wordEnd)) }
                                append(p.substring(cur.wordEnd, cur.end))
                            } else append(p.substring(cur.start, cur.end))
                        }
                        append(p.substring(cur.end))
                    } else append(p)
                }
                val isHeading = i == 0 && p == ch?.title && p.length < 120
                Box {
                    Text(
                        text,
                        color = colors.text,
                        style = LocalTextStyle.current.merge(readerTextStyle(s, fontFamily, isHeading)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (hl != null) Color(hl.highlightColor) else Color.Transparent)
                            .combinedClickable(
                                onClick = { chrome = !chrome },
                                onDoubleClick = { PlaybackHub.readFrom(chapter, i) },
                                onLongClick = { paraMenu = i },
                            )
                            .padding(vertical = (s.fontSize * s.paraSpacing / 2f).dp),
                    )
                    paraMenuFor(i)
                }
            }
            item {
                Spacer(Modifier.height(24.dp))
                if (chapter < c.chapters.size - 1) {
                    OutlinedButton(onClick = { goChapter(chapter + 1) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Next: ${c.chapters[chapter + 1].title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else Text("The end", color = colors.text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Spacer(Modifier.height(80.dp))
            }
        }
    }

    if (showToc) ContentsSheet(id, c, chapter, onDismiss = { showToc = false }) { chI, para ->
        showToc = false; goChapter(chI, para)
    }
    if (showSearch) SearchSheet(c, onDismiss = { showSearch = false }) { chI, para -> showSearch = false; goChapter(chI, para) }
    if (showLook) AppearanceSheet(onMore = { showLook = false; nav.navigate("reading") }) { showLook = false }
    if (showSleep) SleepTimerSheet { showSleep = false }
    if (showSpeed) SpeedSheet(if (isThisBook) now.speed else s.speed) { showSpeed = false }
}

private fun copy(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text))
}

@Composable
private fun ContentsSheet(id: String, c: BookContent, current: Int, onDismiss: () -> Unit, onGo: (Int, Int) -> Unit) {
    val books by Library.books.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == id } ?: return
    var tab by remember { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Contents") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Bookmarks") })
            Tab(tab == 2, { tab = 2 }, text = { Text("Highlights") })
        }
        LazyColumn(Modifier.fillMaxWidth().height(520.dp)) {
            when (tab) {
                0 -> itemsIndexed(c.chapters) { i, chp ->
                    ListItem(
                        headlineContent = { Text(chp.title, fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal) },
                        supportingContent = { Text("${chp.paragraphs.size} paragraphs") },
                        modifier = Modifier.clickable { onGo(i, 0) },
                    )
                }
                else -> {
                    val list = book.bookmarks.filter { if (tab == 1) it.highlightColor == 0 else it.highlightColor != 0 }.sortedByDescending { it.createdAt }
                    if (list.isEmpty()) item { Text("Nothing here yet. Long-press a paragraph to bookmark or highlight it.", Modifier.padding(24.dp)) }
                    itemsIndexed(list) { _, bm ->
                        ListItem(
                            headlineContent = { Text(bm.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(c.chapters.getOrNull(bm.position.chapter)?.title ?: "") },
                            trailingContent = {
                                IconButton(onClick = { Library.update(id) { b -> b.copy(bookmarks = b.bookmarks.filterNot { it.id == bm.id }) } }) {
                                    Text("✕")
                                }
                            },
                            modifier = Modifier.clickable { onGo(bm.position.chapter, bm.position.paragraph) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchSheet(c: BookContent, onDismiss: () -> Unit, onGo: (Int, Int) -> Unit) {
    var q by remember { mutableStateOf("") }
    val results by produceState(emptyList<Triple<Int, Int, String>>(), q) {
        if (q.length < 2) { value = emptyList(); return@produceState }
        value = withContext(Dispatchers.Default) {
            val out = ArrayList<Triple<Int, Int, String>>()
            c.chapters.forEachIndexed { ci, chp ->
                chp.paragraphs.forEachIndexed { pi, p ->
                    val idx = p.indexOf(q, ignoreCase = true)
                    if (idx >= 0 && out.size < 300) {
                        val a = (idx - 40).coerceAtLeast(0); val b = (idx + q.length + 60).coerceAtMost(p.length)
                        out.add(Triple(ci, pi, (if (a > 0) "…" else "") + p.substring(a, b) + (if (b < p.length) "…" else "")))
                    }
                }
            }
            out
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(q, { q = it }, label = { Text("Search in book") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("${results.size} results", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
        }
        LazyColumn(Modifier.fillMaxWidth().height(480.dp)) {
            itemsIndexed(results) { _, (ci, pi, snippet) ->
                ListItem(headlineContent = { Text(snippet, maxLines = 3) },
                    supportingContent = { Text(c.chapters[ci].title, maxLines = 1) },
                    modifier = Modifier.clickable { onGo(ci, pi) })
            }
        }
    }
}

@Composable
fun AppearanceSheet(onMore: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var brightness by remember { mutableStateOf(-1f) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text("Appearance", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text("Theme")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system" to (if (styleFor(s.appStyle) != null) "Match app" else "Auto"), "light" to "Light", "sepia" to "Sepia", "dark" to "Dark", "black" to "Black").forEach { (k, l) ->
                    FilterChip(s.theme == k, { Prefs.update { it.copy(theme = k) } }, label = { Text(l) })
                }
            }
            Text("Font")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderFonts.forEach { (k, l) ->
                    FilterChip(s.fontFamily == k, { Prefs.update { it.copy(fontFamily = k) } }, label = { Text(l) })
                }
            }
            Text("Text size ${s.fontSize}")
            Slider(s.fontSize.toFloat(), { v -> Prefs.update { it.copy(fontSize = v.toInt()) } }, valueRange = 12f..36f)
            Text("Line spacing ${"%.2f".format(s.lineHeight)}")
            Slider(s.lineHeight, { v -> Prefs.update { it.copy(lineHeight = v) } }, valueRange = 1.1f..2.2f)
            Text("Margins ${s.margin}")
            Slider(s.margin.toFloat(), { v -> Prefs.update { it.copy(margin = v.toInt()) } }, valueRange = 4f..64f)
            Text("Screen brightness")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(if (s.readerBrightness < 0) 0.5f else s.readerBrightness, { v -> Prefs.update { it.copy(readerBrightness = v) } },
                    valueRange = 0f..1f, modifier = Modifier.weight(1f))
                FilterChip(s.readerBrightness < 0, { Prefs.update { it.copy(readerBrightness = -1f) } }, label = { Text("Auto") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Justify text", Modifier.weight(1f)); Switch(s.justify, { v -> Prefs.update { it.copy(justify = v) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Follow the voice (auto-scroll)", Modifier.weight(1f)); Switch(s.followTts, { v -> Prefs.update { it.copy(followTts = v) } })
            }
            if (onMore != null) androidx.compose.material3.OutlinedButton(onClick = onMore, modifier = Modifier.fillMaxWidth()) {
                Text("All reading settings: taps, swipes, colours, full screen…")
            }
            Text("Page turning")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(s.pageMode, { Prefs.update { it.copy(pageMode = true) } }, label = { Text("Pages (swipe or tap edges)") })
                FilterChip(!s.pageMode, { Prefs.update { it.copy(pageMode = false) } }, label = { Text("Scroll") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Volume keys turn pages", Modifier.weight(1f)); Switch(s.volumeKeysTurnPages, { v -> Prefs.update { it.copy(volumeKeysTurnPages = v) } })
            }
        }
    }
}
