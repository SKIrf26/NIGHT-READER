package app.nightowl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Prefs
import app.nightowl.dropbox.DropboxClient
import app.nightowl.importer.AutoImport
import kotlinx.coroutines.launch

@Composable
fun AutoImportSettings(onChooseDropboxFolder: () -> Unit = {}) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val account by DropboxClient.account.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var path by remember(s.autoDropboxPath) { mutableStateOf(s.autoDropboxPath) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            AutoImport.keepAccess(uri)
            Prefs.update { it.copy(autoFolders = (it.autoFolders + uri.toString()).distinct(), autoImport = true) }
            UiEvents.background.launch { AutoImport.checkNow(manual = true) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Drop books into a folder and they're added to your library the next time you open Night Reader. " +
            "A folder of MP3s becomes one audiobook. Books you remove won't be added again.",
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Import new books automatically", Modifier.weight(1f))
            Switch(s.autoImport, { v -> Prefs.update { it.copy(autoImport = v) } })
        }
        if (s.autoImport) {
            Text("Folders on this phone", style = MaterialTheme.typography.titleSmall)
            if (s.autoFolders.isEmpty()) Text("None yet. Tip: make a folder like Download/Books.", style = MaterialTheme.typography.bodySmall)
            s.autoFolders.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Folder, null)
                    Text("  " + AutoImport.label(f), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = {
                        AutoImport.forget(Uri.parse(f))
                        Prefs.update { it.copy(autoFolders = it.autoFolders - f) }
                    }) { Icon(Icons.Default.Close, "Stop watching") }
                }
            }
            OutlinedButton(onClick = { pick.launch(null) }) { Text("Add a folder to watch") }

            Text("Dropbox inbox", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            if (!DropboxClient.configured || account == null) {
                Text("Connect Dropbox (below) to also watch a Dropbox folder.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Watch a Dropbox folder", Modifier.weight(1f))
                    Switch(s.autoDropbox, { v -> Prefs.update { it.copy(autoDropbox = v) } })
                }
                if (s.autoDropbox) {
                    OutlinedTextField(path, { v ->
                        path = v
                        Prefs.update { it.copy(autoDropboxPath = "/" + v.trim().trim('/')) } // saved as you type
                    }, singleLine = true, label = { Text("Dropbox folder (/ = whole Dropbox)") },
                        modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = onChooseDropboxFolder) { Text("Choose the folder in Dropbox…") }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Stream audiobooks (off = download them)", Modifier.weight(1f))
                        Switch(s.autoDropboxStream, { v -> Prefs.update { it.copy(autoDropboxStream = v) } })
                    }
                    Text("Night Reader creates this folder in your Dropbox if it isn't there.", style = MaterialTheme.typography.bodySmall)
                }
            }
            OutlinedButton(onClick = { UiEvents.background.launch { AutoImport.checkNow(manual = true) } },
                modifier = Modifier.padding(top = 8.dp)) { Text("Check for new books now") }
        }
    }
}
