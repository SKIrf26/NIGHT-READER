package app.nightowl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.gen.AudiobookMaker
import kotlinx.coroutines.launch
import java.io.File

fun makeAudiobookLabel(b: Book, running: AudiobookMaker.State?): String = when {
    running != null && running.bookId == b.id && running.alignWith == null && running.error == null ->
        "Making audiobook… ${(running.fraction * 100).toInt()}%"
    AudiobookMaker.isGenerated(b) -> "Recorded audiobook…"
    else -> "Make audiobook…"
}

private fun hours(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

private fun voiceName(key: String?): String {
    val v = key?.substringAfter('|', "")?.ifBlank { null }
    return v?.replace('_', ' ')?.replace('-', ' ') ?: "your phone's default voice"
}

/** Start, follow, export or delete the recorded-audiobook version of an ebook. */
@Composable
fun MakeAudiobookDialog(book: Book, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by AudiobookMaker.state.collectAsStateWithLifecycle()
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val currentVoice = book.voice ?: "${s.ttsEngine}|${s.ttsVoice}"
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) UiEvents.background.launch {
            runCatching { AudiobookMaker.export(ctx, Library.get(book.id) ?: book, uri) }
                .onSuccess { UiEvents.snackbar.tryEmit("Saved $it audio files") }
                .onFailure { UiEvents.snackbar.tryEmit("Couldn't save: ${it.message}") }
        }
        onDismiss()
    }
    val mine = st?.takeIf { it.bookId == book.id && it.alignWith == null }
    val busyOther = st?.takeIf { (it.bookId != book.id || it.alignWith != null) && it.error == null }

    when {
        mine != null && mine.error == null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Making audiobook") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { mine.fraction }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("${(mine.fraction * 100).toInt()}% · chapter ${mine.chapter + 1} of ${mine.chapters}" +
                        (mine.etaMs?.let { " · about ${hours(it)} left" } ?: ""))
                    Spacer(Modifier.height(8.dp))
                    Text("You can lock the phone or use other apps. Progress is in the notification.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
            dismissButton = { TextButton(onClick = { AudiobookMaker.cancel(ctx); onDismiss() }) { Text("Stop") } },
        )
        busyOther != null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("One at a time") },
            text = { Text("Night Reader is making “${busyOther.title}” (${(busyOther.fraction * 100).toInt()}%). Start this one when it's done.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
        AudiobookMaker.isGenerated(book) -> {
            val used = AudiobookMaker.voiceUsed(book)
            val size = remember(book.id) { book.tracks.sumOf { t -> Uri.parse(t.uri).path?.let { File(it).length() } ?: 0L } }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Recorded audiobook") },
                text = {
                    Column {
                        Text("Recorded with ${voiceName(used)}: ${hours(book.tracks.sumOf { it.durationMs })} of audio, " +
                            "${size / 1_000_000} MB. It plays with highlighting and captions, on the watch and on speakers.")
                        if (used != null && used != currentVoice) {
                            Spacer(Modifier.height(8.dp))
                            Text("Your voice has changed since. Remake it to use ${voiceName(currentVoice)}.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    Row {
                        TextButton(onClick = { exporter.launch(null) }) { Text("Save files…") }
                        TextButton(onClick = { AudiobookMaker.remove(book); AudiobookMaker.start(ctx, book.id); onDismiss() }) { Text("Remake") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { AudiobookMaker.remove(book); UiEvents.snackbar.tryEmit("Recording deleted"); onDismiss() }) { Text("Delete") }
                },
            )
        }
        else -> AlertDialog(
            onDismissRequest = { AudiobookMaker.clearError(); onDismiss() },
            title = { Text("Make an audiobook?") },
            text = {
                Column {
                    mine?.error?.let {
                        Text("Last try stopped: $it. Starting again carries on from the last finished chapter.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text("Night Reader will record the whole book with ${voiceName(currentVoice)}, chapter by chapter. " +
                        "Afterwards it plays like a real audiobook: no gaps between sentences, highlighting and captions " +
                        "still work, and you can send it to your watch, cast it, or save the files.")
                    Spacer(Modifier.height(8.dp))
                    Text("About ${hours(AudiobookMaker.estimateMs(book))} of audio, roughly " +
                        "${AudiobookMaker.estimateBytes(book) / 1_000_000} MB. Making it can take from a fraction of that time " +
                        "to longer, depending on the voice and phone. Plugging in is a good idea.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { AudiobookMaker.clearError(); AudiobookMaker.start(ctx, book.id); onDismiss() }) {
                    Text(if (mine?.error != null) "Continue" else "Start")
                }
            },
            dismissButton = { TextButton(onClick = { AudiobookMaker.clearError(); onDismiss() }) { Text("Cancel") } },
        )
    }
}
