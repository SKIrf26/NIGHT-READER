package app.nightowl.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import app.nightowl.CrashLog
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.heightIn
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.importer.ImportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

object UiEvents {
    val openBook = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val openNowPlaying = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val openRoute = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val importing = MutableStateFlow(false)

    /** Work that must finish even if you leave the screen that started it (imports, saving files, signing in). */
    val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    /** Runs an import in the background and reports what was added and what failed. */
    fun runImport(block: suspend () -> ImportResult) {
        background.launch {
            importing.value = true
            val r = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() } }
                    catch (e: Throwable) { ImportResult(emptyList(), listOf(e.message ?: "Import failed")) }
            importing.value = false
            report(r)
        }
    }
    val snackbar = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Files that couldn't be added, shown as a full list. */
    val importProblems = kotlinx.coroutines.flow.MutableStateFlow<ImportResult?>(null)

    fun report(r: ImportResult) {
        if (r.errors.isNotEmpty()) { importProblems.value = r; return }
        snackbar.tryEmit(if (r.added.isNotEmpty()) "Added ${r.added.size} book${if (r.added.size == 1) "" else "s"}" else "Nothing to import")
    }
}

fun routeFor(id: String): String {
    val b = Library.get(id) ?: return "library"
    return when (b.kind) {
        BookKind.AUDIO -> "player/$id"
        BookKind.COMIC -> "comic/$id"
        BookKind.EBOOK -> "reader/$id"
    }
}

@Composable
fun AppRoot() {
    NightTheme {
        val nav = rememberNavController()
        LaunchedEffect(Unit) { UiEvents.openBook.collect { nav.navigate(routeFor(it)) } }
        LaunchedEffect(Unit) {
            PlaybackHub.message.collect { m -> if (m != null) { UiEvents.snackbar.tryEmit(m); PlaybackHub.clearMessage() } }
        }
        LaunchedEffect(Unit) { UiEvents.openRoute.collect { r -> if (nav.currentDestination?.route != r) nav.navigate(r) } }
        LaunchedEffect(Unit) {
            UiEvents.openNowPlaying.collect { PlaybackHub.currentBookId?.let { nav.navigate(routeFor(it)) } }
        }
        val snack = remember { androidx.compose.material3.SnackbarHostState() }
        LaunchedEffect(Unit) { UiEvents.snackbar.collect { snack.showSnackbar(it, withDismissAction = true) } }
        Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            NavHost(nav, startDestination = "library") {
                composable("library") { LibraryScreen(nav) }
                composable("reader/{id}") { ReaderScreen(nav, it.arguments?.getString("id") ?: "") }
                composable("player/{id}") { PlayerScreen(nav, it.arguments?.getString("id") ?: "") }
                composable("comic/{id}") { ComicScreen(nav, it.arguments?.getString("id") ?: "") }
                composable("pdf/{id}") { PdfPagesScreen(nav, it.arguments?.getString("id") ?: "") }
                composable("voices") { VoicesScreen(nav) }
                composable("settings") { SettingsScreen(nav) }
                composable("reading") { ReadingSettingsScreen(nav) }
                composable("dropbox") { DropboxScreen(nav) }
            }
        }
        CaptionOverlay()
        androidx.compose.material3.SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
        CrashReportDialog()
        ImportProblemsDialog()
        }
    }
}

// ------------------------------------------------------------------------ covers

private val coverCache = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

@Composable
fun CoverImage(path: String?, title: String, modifier: Modifier = Modifier) {
    val bmp by produceState<Bitmap?>(coverCache.get(path ?: ""), path) {
        if (path == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeFile(path, o)?.also { coverCache.put(path, it) }
            }.getOrNull()
        }
    }
    val b = bmp
    if (b != null) {
        Image(b.asImageBitmap(), title, modifier.clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop)
    } else {
        val hue = (abs(title.hashCode()) % 360).toFloat()
        Box(
            modifier.clip(MaterialTheme.shapes.small).background(Color.hsv(hue, 0.45f, 0.42f)).padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                maxLines = 5, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        }
    }
}

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// ------------------------------------------------------------------------ mini player

@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    val id = now.bookId ?: return
    val book = Library.get(id) ?: return
    Surface(tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth().clickable { onOpen() }) {
        Column(Modifier.navigationBarsPadding()) {
            LinearProgressIndicator(progress = { now.progress }, modifier = Modifier.fillMaxWidth().height(2.dp))
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(book.coverPath, book.title, Modifier.size(44.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(now.chapterTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (sleep.active) Icon(Icons.Default.Bedtime, "Sleep timer on", tint = MoonGold, modifier = Modifier.size(18.dp))
                IconButton(onClick = { PlaybackHub.toggle() }) {
                    Icon(if (now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause")
                }
            }
        }
    }
}

// ------------------------------------------------------------------------ sleep timer sheet

@Composable
fun SleepTimerSheet(onDismiss: () -> Unit) {
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    val s by Prefs.settings.collectAsStateWithLifecycle()
    var custom by remember { mutableFloatStateOf(s.sleepDefaultMin.toFloat()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text("Sleep timer", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            if (sleep.active) {
                Text(
                    if (sleep.endOfChapter) "Stopping at the end of this chapter"
                    else "Stopping in ${formatMs(sleep.remainingMs)}",
                    style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!sleep.endOfChapter) {
                        OutlinedButton(onClick = { PlaybackHub.extendSleep(5) }) { Text("+5 min") }
                        OutlinedButton(onClick = { PlaybackHub.extendSleep(15) }) { Text("+15 min") }
                    }
                    TextButton(onClick = { PlaybackHub.cancelSleepTimer(); onDismiss() }) { Text("Turn off") }
                }
                if (s.shakeToExtend && !sleep.endOfChapter) {
                    Spacer(Modifier.height(8.dp))
                    Text("Tip: shake your phone to restart the timer without looking.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(20.dp))
                Text("Change to", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(5, 10, 15, 20, 30, 45, 60, 90, 120).forEach { m ->
                    AssistChip(onClick = { PlaybackHub.startSleepTimer(m); onDismiss() },
                        label = { Text(if (m < 60) "$m min" else "${m / 60}h${if (m % 60 != 0) " ${m % 60}m" else ""}") })
                }
                AssistChip(onClick = { PlaybackHub.startSleepEndOfChapter(); onDismiss() }, label = { Text("End of chapter") })
            }
            Spacer(Modifier.height(16.dp))
            Text("Custom: ${custom.toInt()} min")
            Slider(value = custom, onValueChange = { custom = it }, valueRange = 1f..180f)
            Row {
                TextButton(onClick = { PlaybackHub.startSleepTimer(custom.toInt()); onDismiss() }) { Text("Start custom timer") }
            }
            Spacer(Modifier.height(8.dp))
            Text("Volume fades out over the last ${s.sleepFadeSec}s. When you resume, playback rewinds " +
                "${s.rewindAfterSleepSec}s so you don't lose your place.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ------------------------------------------------------------------------ speed sheet

@Composable
fun SpeedSheet(current: Float, onDismiss: () -> Unit) {
    var v by remember { mutableFloatStateOf(current) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text("Speed  ${"%.2f".format(v)}×", style = MaterialTheme.typography.titleLarge)
            Slider(value = v, onValueChange = { v = (it * 20).toInt() / 20f }, onValueChangeFinished = { PlaybackHub.setSpeed(v) },
                valueRange = 0.5f..3.5f)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f).forEach { p ->
                    FilterChip(selected = abs(v - p) < 0.01f, onClick = { v = p; PlaybackHub.setSpeed(p) },
                        label = { Text("${p}×") })
                }
            }
        }
    }
}

@Composable
fun FileExists(path: String?): Boolean = remember(path) { path != null && File(path).exists() }

@Composable
fun rememberToggle(initial: Boolean = false) = remember { mutableStateOf(initial) }

@Composable
fun SpacerW(w: Int) = Spacer(Modifier.width(w.dp))


/** After an unexpected stop: offer to send the saved error report. */
@Composable
private fun CrashReportDialog() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var report by remember { mutableStateOf(CrashLog.pending()) }
    val r = report ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { CrashLog.clear(); report = null },
        title = { Text("Night Reader stopped unexpectedly") },
        text = { Text("Sorry about that. A short error report was saved (no book text or personal info). " +
            "Sending it lets the problem be fixed quickly.") },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "Night Reader crash report")
                    .putExtra(android.content.Intent.EXTRA_TEXT, r)
                runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "Send crash report")) }
                CrashLog.clear(); report = null
            }) { Text("Send report") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = {
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Night Reader crash report", r))
                UiEvents.snackbar.tryEmit("Crash report copied")
                CrashLog.clear(); report = null
            }) { Text("Copy") }
        },
    )
}


@Composable
private fun ImportProblemsDialog() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val r by UiEvents.importProblems.collectAsStateWithLifecycle()
    val res = r ?: return
    val text = res.errors.joinToString("\n")
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { UiEvents.importProblems.value = null },
        title = { Text(if (res.added.isEmpty()) "Couldn't add these" else "Added ${res.added.size}, but ${res.errors.size} couldn't be added") },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(res.errors.size) { i -> Text("• " + res.errors[i], Modifier.padding(vertical = 4.dp),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { UiEvents.importProblems.value = null }) { Text("OK") } },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Import problems", text))
                UiEvents.importProblems.value = null
                UiEvents.snackbar.tryEmit("Copied")
            }) { Text("Copy") }
        },
    )
}
