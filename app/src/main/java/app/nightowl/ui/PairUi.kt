package app.nightowl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.pair.PairSync
import app.nightowl.pair.Speech
import kotlinx.coroutines.launch

/** Label for the menu item that opens [PairDialog]. */
fun pairLabel(b: Book): String = when {
    b.companionId != null && Library.get(b.companionId!!) != null ->
        if (b.kind == BookKind.AUDIO) "Switch to the ebook" else "Switch to the audiobook"
    b.kind == BookKind.AUDIO -> "Pair with its ebook…"
    else -> "Pair with its audiobook…"
}

/**
 * Pairs [book] with its other half, or — when already paired — finds the same spot in the other one
 * and switches to it.
 */
@Composable
fun PairDialog(nav: NavController, book: Book, forcePick: Boolean = false, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val other = PairSync.companionOf(book)
    var picking by remember { mutableStateOf(forcePick || other == null) }
    var askModel by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val status by PairSync.status.collectAsStateWithLifecycle()
    val dl by Speech.download.collectAsStateWithLifecycle()
    val otherWord = if (book.kind == BookKind.AUDIO) "ebook" else "audiobook"

    fun switchNow() {
        val o = PairSync.companionOf(book) ?: return
        working = true
        scope.launch {
            val wasPlaying = PlaybackHub.now.value.isPlaying && PlaybackHub.currentBookId == book.id
            if (PlaybackHub.currentBookId == book.id) { PlaybackHub.saveProgress(); PlaybackHub.pause() }
            val src = Library.get(book.id) ?: book
            val found = runCatching {
                if (src.kind == BookKind.AUDIO) PairSync.audioToText(ctx, src, o, src.position.chapter, src.position.positionMs)
                else PairSync.textToAudio(ctx, src, o, src.position)
            }.getOrNull()
            working = false
            onDismiss()
            if (found == null) { UiEvents.snackbar.tryEmit("Couldn't read the $otherWord to find your place"); return@launch }
            Library.update(o.id) { it.copy(position = found.position) }
            PlaybackHub.open(o.id, found.position, autoplay = wasPlaying)
            nav.navigate(routeFor(o.id))
            UiEvents.snackbar.tryEmit(
                if (found.exact) "Picked up in the $otherWord right where you were"
                else "Jumped to about the same point in the $otherWord. It may be a little off."
            )
        }
    }

    when {
        picking -> {
            val cands = remember(book.id) { PairSync.candidates(book) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Pick the $otherWord of “${book.title}”") },
                text = {
                    Column {
                        Text("Night Reader will keep your place in step between the two, like Whispersync, " +
                            "using any DRM-free copies you own.", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.padding(4.dp))
                        if (cands.isEmpty()) Text("Add the $otherWord to your library first, then come back here.")
                        LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            items(cands, key = { it.first.id }) { (b, score) ->
                                Row(Modifier.fillMaxWidth().clickable {
                                    PairSync.link(book.id, b.id)
                                    UiEvents.snackbar.tryEmit(if (book.kind == BookKind.EBOOK)
                                        "Paired. For read-along, tap ⋮ → Read along with the audiobook" else "Paired with “${b.title}”")
                                    picking = false
                                    if (forcePick) onDismiss()
                                }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    CoverImage(b.coverPath, b.title, Modifier.size(40.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            fontWeight = if (score >= 0.5) FontWeight.Bold else FontWeight.Normal)
                                        val sub = listOfNotNull(b.author.ifBlank { null }, if (score >= 0.5) "Looks like a match" else null)
                                        if (sub.isNotEmpty()) Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    Row {
                        if (book.companionId != null) TextButton(onClick = {
                            PairSync.unlink(book.id); UiEvents.snackbar.tryEmit("Unpaired"); onDismiss()
                        }) { Text("Unpair") }
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                    }
                },
            )
        }
        working || dl != null -> AlertDialog(
            onDismissRequest = {},
            title = { Text(if (dl != null) "Downloading speech model" else "Finding your place") },
            text = {
                Column {
                    if (dl != null) {
                        LinearProgressIndicator(progress = { dl ?: 0f }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.padding(4.dp))
                        Text("${((dl ?: 0f) * 100).toInt()}% · one time only, then it works offline")
                    } else Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(status ?: "Working…")
                    }
                }
            },
            confirmButton = {},
        )
        askModel || (!Speech.isReady(ctx) && !working) -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Find your exact place?") },
            text = {
                Text("To match the $otherWord to the exact sentence, Night Reader listens to a few seconds of the " +
                    "audiobook on your phone. That needs a one-time 40 MB download (English). Nothing is sent anywhere.\n\n" +
                    "Without it, Night Reader jumps to about the same point by percentage.")
            },
            confirmButton = {
                TextButton(onClick = {
                    askModel = false
                    scope.launch {
                        val ok = runCatching { Speech.downloadModel(ctx) }.isSuccess
                        if (!ok) UiEvents.snackbar.tryEmit("Download failed. Check your connection; using the approximate spot for now.")
                        switchNow()
                    }
                }) { Text("Download (40 MB)") }
            },
            dismissButton = { TextButton(onClick = { askModel = false; switchNow() }) { Text("Approximate is fine") } },
        )
        else -> androidx.compose.runtime.LaunchedEffect(Unit) { switchNow() }
    }
}
