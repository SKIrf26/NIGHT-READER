package app.nightowl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub

/** The big "Continue listening" card at the top of the library. */
@Composable
fun ContinueCard(book: Book, onOpen: () -> Unit) {
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    var showSleep by remember { mutableStateOf(false) }
    val mine = now.bookId == book.id
    val playing = mine && now.isPlaying
    val progress = if (mine) now.progress else book.progress
    val detail = when (book.kind) {
        BookKind.AUDIO -> {
            val track = book.tracks.getOrNull(book.position.chapter)?.title
            val left = (book.totalDurationMs * (1f - progress)).toLong()
            listOfNotNull(track, if (book.totalDurationMs > 0) "${formatMs(left)} left" else null).joinToString(" · ")
        }
        else -> listOfNotNull(book.chapterTitles.getOrNull(book.position.chapter), "${(progress * 100).toInt()}%").joinToString(" · ")
    }
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(16.dp)) {
            CoverImage(book.coverPath, book.title, Modifier.width(88.dp).height(128.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f).height(128.dp)) {
                Text(if (book.kind == BookKind.AUDIO) "CONTINUE LISTENING" else "CONTINUE READING",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                Text(book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp))
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.outline)
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { if (mine) PlaybackHub.toggle() else PlaybackHub.open(book.id, autoplay = true) }, modifier = Modifier.height(40.dp)) {
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                        Text(if (playing) " Pause" else " Resume")
                    }
                    OutlinedIconButton(onClick = { showSleep = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Bedtime, "Sleep timer", tint = if (sleep.active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
    if (showSleep) SleepTimerSheet { showSleep = false }
}

fun continueBook(books: List<Book>): Book? = books
    .filter { it.kind != BookKind.COMIC && it.lastOpenedAt > 0 && !it.finished }
    .maxByOrNull { it.lastOpenedAt }
