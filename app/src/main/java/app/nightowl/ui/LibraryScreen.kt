package app.nightowl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.importer.Importer
import app.nightowl.wear.WearSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by Library.books.collectAsStateWithLifecycle()
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val importing by UiEvents.importing.collectAsStateWithLifecycle()
    val transfer by WearSync.transfer.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    var filter by remember { mutableStateOf("All") }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Book?>(null) }
    var confirmDelete by remember { mutableStateOf<Book?>(null) }

    LaunchedEffect(transfer) { transfer?.let { UiEvents.snackbar.tryEmit(it) } }

    fun runImport(block: suspend () -> app.nightowl.importer.ImportResult) = UiEvents.runImport(block)

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) runImport { Importer.importUris(ctx, uris) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) runImport { Importer.importFolder(ctx, uri) }
    }

    val filtered = books
        .filter {
            when (filter) {
                "Reading" -> it.progress > 0f && !it.finished
                "Audiobooks" -> it.kind == BookKind.AUDIO
                "Ebooks" -> it.kind == BookKind.EBOOK
                "Comics" -> it.kind == BookKind.COMIC
                "Favorites" -> it.favorite
                "Finished" -> it.finished
                else -> true
            }
        }
        .filter { query.isBlank() || it.title.contains(query, true) || it.author.contains(query, true) }
        .let { list ->
            when (s.librarySort) {
                "title" -> list.sortedBy { it.title.lowercase() }
                "author" -> list.sortedBy { it.author.lowercase() }
                "added" -> list.sortedByDescending { it.addedAt }
                "progress" -> list.sortedByDescending { it.progress }
                else -> list.sortedByDescending { maxOf(it.lastOpenedAt, it.addedAt) }
            }
        }

    val hero = if (filter == "All" && query.isBlank()) continueBook(books) else null

    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(title = {
                    TextField(query, { query = it }, placeholder = { Text("Search title or author") }, singleLine = true,
                        keyboardOptions = KeyboardOptions.Default, modifier = Modifier.fillMaxWidth())
                }, actions = { IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Default.Close, "Close search") } })
            } else {
                TopAppBar(
                    title = { Text("Night Reader", style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        app.nightowl.cast.CastButton()
                        IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                        Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                listOf("recent" to "Recently read", "added" to "Recently added", "title" to "Title",
                                    "author" to "Author", "progress" to "Progress").forEach { (k, l) ->
                                    DropdownMenuItem(text = { Text((if (s.librarySort == k) "✓ " else "") + l) },
                                        onClick = { Prefs.update { it.copy(librarySort = k) }; sortMenu = false })
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(moreMenu, { moreMenu = false }) {
                                DropdownMenuItem(text = { Text(if (s.libraryGrid) "Show as list" else "Show as grid") },
                                    leadingIcon = { Icon(if (s.libraryGrid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, null) },
                                    onClick = { moreMenu = false; Prefs.update { it.copy(libraryGrid = !it.libraryGrid) } })
                                DropdownMenuItem(text = { Text("Voices") }, leadingIcon = { Icon(Icons.Default.RecordVoiceOver, null) },
                                    onClick = { moreMenu = false; nav.navigate("voices") })
                                DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Default.Settings, null) },
                                    onClick = { moreMenu = false; nav.navigate("settings") })
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(onClick = { addMenu = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add") },
                    modifier = Modifier.semantics { contentDescription = "Add books" })
                DropdownMenu(addMenu, { addMenu = false }) {
                    DropdownMenuItem(text = { Text("Books or audio files…") }, leadingIcon = { Icon(Icons.Default.NoteAdd, null) },
                        onClick = { addMenu = false; pickFiles.launch(arrayOf("*/*")) })
                    DropdownMenuItem(text = { Text("A whole folder…") }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) },
                        onClick = { addMenu = false; pickFolder.launch(null) })
                    DropdownMenuItem(text = { Text("From Dropbox…") }, leadingIcon = { Icon(Icons.Default.Cloud, null) },
                        onClick = { addMenu = false; nav.navigate("dropbox") })
                }
            }
        },
        bottomBar = { MiniPlayer { PlaybackHub.currentBookId?.let { nav.navigate(routeFor(it)) } } },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All", "Reading", "Audiobooks", "Ebooks", "Comics", "Favorites", "Finished")) { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) })
                }
            }
            if (books.isEmpty()) {
                EmptyLibrary()
            } else if (s.libraryGrid) {
                LazyVerticalGrid(GridCells.Adaptive(112.dp), contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    hero?.let { h -> item(key = "hero", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        ContinueCard(h) { nav.navigate(routeFor(h.id)) }
                    } }
                    items(filtered, key = { it.id }) { b ->
                        Box {
                            Column(Modifier.combinedClickable(onClick = { nav.navigate(routeFor(b.id)) }, onLongClick = { menuFor = b })) {
                                CoverImage(b.coverPath, b.title, Modifier.fillMaxWidth().aspectRatio(0.68f))
                                Spacer(Modifier.height(4.dp))
                                LinearProgressIndicator(progress = { b.progress }, modifier = Modifier.fillMaxWidth().height(3.dp))
                                Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    KindIcon(b)
                                    Text(" " + (b.author.ifBlank { b.format }), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            BookMenu(menuFor == b, b, { menuFor = null }, { confirmDelete = it })
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    hero?.let { h -> item(key = "hero") { ContinueCard(h) { nav.navigate(routeFor(h.id)) } } }
                    items(filtered, key = { it.id }) { b ->
                        Box {
                            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { nav.navigate(routeFor(b.id)) }, onLongClick = { menuFor = b })) {
                                CoverImage(b.coverPath, b.title, Modifier.width(56.dp).height(82.dp))
                                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                    Text(b.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(b.author, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        KindIcon(b)
                                        Text(" ${b.format} · ${(b.progress * 100).toInt()}%" +
                                            (if (b.kind == BookKind.AUDIO) " · ${formatMs(b.totalDurationMs)}" else "") +
                                            (if (b.listenedMs > 60_000) " · listened ${formatMs(b.listenedMs)}" else ""),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(progress = { b.progress }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                            BookMenu(menuFor == b, b, { menuFor = null }, { confirmDelete = it })
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove “${b.title}”?") },
            text = { Text("This removes it from your library along with its progress and bookmarks. Your original file is not deleted.") },
            confirmButton = { TextButton(onClick = {
                if (PlaybackHub.currentBookId == b.id) PlaybackHub.pause()
                // a read-along ebook borrows its audiobook's files: never delete those with the ebook
                if (b.cloudKey != null && !app.nightowl.pair.ReadAlong.markerFile(b).exists()) app.nightowl.dropbox.DropboxSync.cleanup(b)
                // ebooks reading along with this audiobook go back to a voice
                Library.books.value.filter { it.companionId == b.id && app.nightowl.pair.ReadAlong.audioOf(it) == b.id }
                    .forEach { app.nightowl.pair.ReadAlong.remove(it) }
                if (b.companionId != null) app.nightowl.pair.PairSync.unlink(b.id)
                Library.remove(b.id); confirmDelete = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun KindIcon(b: Book) {
    val icon = when (b.kind) {
        BookKind.AUDIO -> Icons.Default.Headphones
        else -> Icons.AutoMirrored.Filled.MenuBook
    }
    Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
    if (b.favorite) Icon(Icons.Default.Favorite, null, Modifier.size(14.dp), tint = MoonGold)
}

@Composable
private fun BookMenu(open: Boolean, b: Book, onClose: () -> Unit, onDelete: (Book) -> Unit) {
    val ctx = LocalContext.current
    DropdownMenu(open, onClose) {
        DropdownMenuItem(text = { Text(if (b.favorite) "Remove from favorites" else "Add to favorites") },
            onClick = { Library.update(b.id) { it.copy(favorite = !it.favorite) }; onClose() })
        DropdownMenuItem(text = { Text(if (b.finished) "Mark as unread" else "Mark as finished") },
            onClick = { Library.update(b.id) { it.copy(finished = !it.finished, progress = if (it.finished) it.progress else 1f) }; onClose() })
        if (b.kind != BookKind.COMIC) {
            DropdownMenuItem(text = { Text("Listen now") }, onClick = { PlaybackHub.open(b.id, autoplay = true); onClose() })
            DropdownMenuItem(text = { Text("Send to watch") }, onClick = { WearSync.sendToWatch(ctx, b); onClose() })
        }
        DropdownMenuItem(text = { Text("Start over") }, onClick = {
            Library.update(b.id) { it.copy(position = app.nightowl.core.model.Position(), progress = 0f, finished = false) }; onClose()
        })
        DropdownMenuItem(text = { Text("Remove") }, onClick = { onDelete(b); onClose() })
    }
}

@Composable
private fun EmptyLibrary() {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("🌙", style = MaterialTheme.typography.displayMedium)
        Spacer(Modifier.height(12.dp))
        Text("Your library is empty", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text("Tap Add to bring in ebooks (EPUB, PDF, MOBI, AZW3, FB2, DOCX, TXT…), comics (CBZ, CBR) " +
            "or audiobooks. Pick several MP3 files at once, or a whole folder, and they become one audiobook played in order.",
            style = MaterialTheme.typography.bodyMedium)
    }
}
