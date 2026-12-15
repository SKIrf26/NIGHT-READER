package app.nightowl.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.dropbox.DbxEntry
import app.nightowl.dropbox.DropboxClient
import app.nightowl.dropbox.DropboxSync
import app.nightowl.importer.Formats
import app.nightowl.importer.TextUtil
import kotlinx.coroutines.launch

@Composable
fun DropboxScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by DropboxClient.account.collectAsStateWithLifecycle()
    val status by DropboxSync.status.collectAsStateWithLifecycle()
    val root = DbxEntry("Dropbox", "", "root", true, 0)
    var here by remember { mutableStateOf(root) }          // folder being shown
    val stack = remember { mutableListOf<DbxEntry>() }      // folders above it
    val path = here.path
    val title = here.name
    var entries by remember { mutableStateOf<List<DbxEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy by UiEvents.importing.collectAsStateWithLifecycle()
    var pasteDialog by remember { mutableStateOf(false) }
    var audioChoice by remember { mutableStateOf<DbxEntry?>(null) }

    LaunchedEffect(account, path) {
        if (account == null) return@LaunchedEffect
        entries = null; error = null
        runCatching { DropboxClient.list(path) }
            .onSuccess { list ->
                entries = list.filter { it.folder || it.name.substringAfterLast('.', "").lowercase().let { e ->
                    e in Formats.ebook || e in Formats.comic || e in Formats.audio || e == "zip" || it.name.lowercase().endsWith(".fb2.zip") } }
                    .sortedWith(compareByDescending<DbxEntry> { it.folder }.thenComparator { a, b -> TextUtil.naturalCompare(a.name, b.name) })
            }
            .onFailure { error = it.message ?: "Couldn't open this folder" }
    }

    fun goUp() {
        here = stack.removeLastOrNull() ?: run { nav.popBackStack(); return }
    }
    BackHandler(enabled = stack.isNotEmpty()) { goUp() }

    // runs in the background: leaving this screen (or the app) doesn't stop the import
    fun import(block: suspend () -> app.nightowl.importer.ImportResult) {
        UiEvents.snackbar.tryEmit("Importing… you can leave this screen; you'll get a message when it's done")
        UiEvents.runImport(block)
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { goUp() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (account != null && DropboxClient.configured) TextButton(onClick = {
                    val folder = here.path.ifBlank { "/" }
                    app.nightowl.core.data.Prefs.update { it.copy(autoImport = true, autoDropbox = true, autoDropboxPath = folder) }
                    UiEvents.snackbar.tryEmit("Auto-import will watch ${if (folder == "/") "your whole Dropbox" else folder}. Checking now…")
                    UiEvents.background.launch { app.nightowl.importer.AutoImport.checkNow(manual = true) }
                }) { Text("Auto-import this folder") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (busy || status != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status ?: "Working…", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            }
            when {
                !DropboxClient.configured -> Message(
                    "Dropbox isn't set up in this version yet",
                    "The app's owner needs to register Night Reader with Dropbox once and add its app key to the build.",
                )
                account == null -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Connect your Dropbox", style = MaterialTheme.typography.titleLarge)
                    Text("Pick books and audiobooks straight from your Dropbox. Your reading position is also saved there, " +
                        "so you can carry on from where you left off on any phone.", style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { DropboxClient.startLogin(ctx) }) { Text("Connect Dropbox") }
                    TextButton(onClick = { DropboxClient.startLogin(ctx, redirect = false); pasteDialog = true }) {
                        Text("Didn't come back to the app? Sign in with a code instead")
                    }
                }
                error != null -> Message("Couldn't open Dropbox", error!!)
                entries == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                else -> {
                    val list = entries!!
                    val audioHere = list.count { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.audio }
                    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
                        if (audioHere > 1) item {
                            Card(Modifier.fillMaxWidth().padding(12.dp)) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("$audioHere audio files in this folder", style = MaterialTheme.typography.titleSmall)
                                    Text("Add them as one audiobook, played in name order. Streaming plays straight from " +
                                        "Dropbox and saves space; downloading lets you listen without internet.",
                                        style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(8.dp))
                                    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(enabled = !busy, onClick = {
                                            val folder = here
                                            import { DropboxSync.streamAudio(folder.name, "dropbox:${folder.id}", list, list) }
                                        }) { Text("Stream") }
                                        OutlinedButton(enabled = !busy, onClick = {
                                            val folder = here
                                            import { DropboxSync.importAudioFolder(folder, list) }
                                        }) { Text("Download") }
                                    }
                                }
                            }
                        }
                        if (list.isNotEmpty() && (list.any { it.folder } || list.count { !it.folder } > 1)) item {
                            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("Add everything in ${if (here.path.isBlank()) "your Dropbox" else "this folder"}", style = MaterialTheme.typography.titleSmall)
                                    Text("Every ebook and comic, subfolders included. Each folder of audio becomes one audiobook " +
                                        "(CD 1 / CD 2 / Part folders are joined into one).", style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(8.dp))
                                    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(enabled = !busy, onClick = { val f = here; import { DropboxSync.importFolderTree(f, stream = true) } }) {
                                            Text("Add all, stream audio") }
                                        OutlinedButton(enabled = !busy, onClick = { val f = here; import { DropboxSync.importFolderTree(f, stream = false) } }) {
                                            Text("Download all") }
                                    }
                                }
                            }
                        }
                        if (list.isEmpty()) item { Message("Nothing here", "No books, comics or audio files in this folder.") }
                        items(list, key = { it.id }) { e ->
                            val ext = e.name.substringAfterLast('.', "").lowercase()
                            ListItem(
                                leadingContent = {
                                    Icon(when {
                                        e.folder -> Icons.Default.Folder
                                        ext in Formats.audio -> Icons.Default.Headphones
                                        ext in Formats.ebook -> Icons.AutoMirrored.Filled.MenuBook
                                        else -> Icons.Default.InsertDriveFile
                                    }, null)
                                },
                                headlineContent = { Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { if (!e.folder) Text("%.1f MB".format(e.size / 1_000_000.0)) },
                                trailingContent = { if (!e.folder) Icon(Icons.Default.CloudDownload, "Add to library") },
                                modifier = Modifier.clickable(enabled = !busy) {
                                    if (e.folder) {
                                        stack.add(here)
                                        here = e
                                    } else if (ext in Formats.audio) audioChoice = e
                                    else import { DropboxSync.importFile(e) }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    audioChoice?.let { f ->
        AlertDialog(
            onDismissRequest = { audioChoice = null },
            title = { Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text("Stream it from Dropbox (saves space, needs internet), or download it to listen offline?") },
            confirmButton = { TextButton(onClick = {
                audioChoice = null
                import { DropboxSync.streamAudio(f.name.substringBeforeLast('.'), "dropbox:${f.id}", listOf(f), entries ?: emptyList()) }
            }) { Text("Stream") } },
            dismissButton = { TextButton(onClick = { audioChoice = null; import { DropboxSync.importFile(f) } }) { Text("Download") } },
        )
    }

    if (pasteDialog) {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteDialog = false },
            title = { Text("Paste the Dropbox code") },
            text = {
                Column {
                    Text("After you tap Allow, Dropbox shows a code. Copy it and paste it here.")
                    OutlinedTextField(code, { code = it }, singleLine = true, label = { Text("Code") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pasteDialog = false
                    UiEvents.background.launch {
                        runCatching { DropboxClient.finishLogin(code) }
                            .onSuccess { UiEvents.snackbar.tryEmit("Dropbox connected") }
                            .onFailure { UiEvents.snackbar.tryEmit(it.message ?: "Dropbox sign-in failed") }
                    }
                }) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { pasteDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Message(title: String, body: String) {
    Column(Modifier.padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun DropboxSettingsSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by DropboxClient.account.collectAsStateWithLifecycle()
    val last by DropboxSync.lastSync.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            !DropboxClient.configured -> Text("Not available in this version.", style = MaterialTheme.typography.bodySmall)
            account == null -> OutlinedButton(onClick = { DropboxClient.startLogin(ctx) }) { Text("Connect Dropbox") }
            else -> {
                Text("Connected as $account")
                Text(if (last > 0) "Positions last synced ${android.text.format.DateUtils.getRelativeTimeSpanString(last)}"
                     else "Reading positions sync through “/Night Reader/progress.json” in your Dropbox.",
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        UiEvents.background.launch {
                            runCatching { DropboxSync.sync() }
                                .onSuccess { n -> UiEvents.snackbar.tryEmit(if (n > 0) "Updated $n book${if (n == 1) "" else "s"} from your other devices" else "Everything is in sync") }
                                .onFailure { UiEvents.snackbar.tryEmit(it.message ?: "Sync failed") }
                        }
                    }) { Text("Sync now") }
                    TextButton(onClick = { DropboxClient.signOut() }) { Text("Disconnect") }
                }
            }
        }
    }
}
