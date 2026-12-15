package app.nightowl.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.gen.AudiobookMaker
import app.nightowl.pair.PairSync
import app.nightowl.pair.ReadAlong
import app.nightowl.pair.Speech
import kotlinx.coroutines.launch

/** Menu label in the reader for a paired ebook, or null when read-along doesn't apply. */
fun readAlongLabel(b: Book, st: AudiobookMaker.State?): String? {
    val audio = PairSync.companionOf(b)?.takeIf { it.kind == BookKind.AUDIO } ?: return null
    if (AudiobookMaker.hasRealNarration(b) && !ReadAlong.isSetUp(b)) return null
    return when {
        st != null && st.bookId == b.id && st.alignWith != null && st.error == null -> "Setting up read-along… ${(st.fraction * 100).toInt()}%"
        ReadAlong.isSetUp(b) -> "Read-along with “${audio.title.take(24)}”…"
        else -> "Read along with the audiobook…"
    }
}

private fun mins(ms: Long): String { val m = (ms / 60_000).coerceAtLeast(1); return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min" }

/** Set up, follow or turn off read-along (play the paired audiobook with the ebook's text highlighted). */
@Composable
fun ReadAlongDialog(book: Book, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st by AudiobookMaker.state.collectAsStateWithLifecycle()
    val dl by Speech.download.collectAsStateWithLifecycle()
    val audio = PairSync.companionOf(book) ?: run { onDismiss(); return }
    val mine = st?.takeIf { it.bookId == book.id && it.alignWith != null }
    val busyOther = st?.takeIf { (it.bookId != book.id || it.alignWith == null) && it.error == null }

    when {
        mine != null && mine.error == null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Setting up read-along") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { mine.fraction }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("${(mine.fraction * 100).toInt()}%" + (mine.etaMs?.let { " · about ${mins(it)} left" } ?: ""))
                    Spacer(Modifier.height(8.dp))
                    Text("Night Reader is listening through “${audio.title}” to match it to the text. You can lock the phone.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
            dismissButton = { TextButton(onClick = { AudiobookMaker.cancel(ctx); onDismiss() }) { Text("Stop") } },
        )
        busyOther != null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("One at a time") },
            text = { Text("Night Reader is busy with “${busyOther.title}” (${(busyOther.fraction * 100).toInt()}%). Try again when it's done.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
        dl != null -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading speech model") },
            text = { Column { LinearProgressIndicator(progress = { dl ?: 0f }, modifier = Modifier.fillMaxWidth())
                Text("${((dl ?: 0f) * 100).toInt()}% · one time only") } },
            confirmButton = {},
        )
        ReadAlong.isSetUp(book) -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Read-along is on") },
            text = {
                Text("Pressing play in this book plays “${audio.title}” with each sentence highlighted, and the pages turn " +
                    "with the narrator. To use a computer voice instead, use ⋮ → Read live with a voice instead of the recording.")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (PlaybackHub.currentBookId == book.id) PlaybackHub.pause()
                    ReadAlong.remove(book); AudiobookMaker.start(ctx, book.id, alignWith = audio.id); onDismiss()
                }) { Text("Redo the sync") }
            },
            dismissButton = {
                TextButton(onClick = {
                    if (PlaybackHub.currentBookId == book.id) { PlaybackHub.pause() }
                    ReadAlong.remove(book)
                    if (PlaybackHub.currentBookId == book.id) PlaybackHub.setNarrator(false)
                    UiEvents.snackbar.tryEmit("Read-along turned off"); onDismiss()
                }) { Text("Turn off") }
            },
        )
        else -> {
            val est = remember(audio.id) { ReadAlong.estimateMs(ctx, audio) }
            val ready = Speech.isReady(ctx)
            AlertDialog(
                onDismissRequest = { AudiobookMaker.clearError(); onDismiss() },
                title = { Text("Read along with the audiobook?") },
                text = {
                    Column {
                        mine?.error?.let {
                            Text("Last try stopped: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                        }
                        Text("Press play in this ebook and hear “${audio.title}” read by its narrator, with each sentence " +
                            "highlighted and the pages turning along.")
                        Spacer(Modifier.height(8.dp))
                        Text("First, Night Reader listens through the audiobook once to match it to the text, on your phone " +
                            "and offline. That takes roughly ${mins(est)} (more on slower phones); you can lock the phone." +
                            (if (!ready) " It needs the 40 MB speech model, downloaded first." else ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        AudiobookMaker.clearError()
                        if (ready) { AudiobookMaker.start(ctx, book.id, alignWith = audio.id); onDismiss() }
                        else UiEvents.background.launch {
                            runCatching { Speech.downloadModel(ctx) }
                                .onSuccess { AudiobookMaker.start(ctx, book.id, alignWith = audio.id) }
                                .onFailure { UiEvents.snackbar.tryEmit("Download failed: ${it.message}") }
                        }
                    }) { Text(if (ready) "Start" else "Download & start") }
                },
                dismissButton = { TextButton(onClick = { AudiobookMaker.clearError(); onDismiss() }) { Text("Cancel") } },
            )
        }
    }
}
