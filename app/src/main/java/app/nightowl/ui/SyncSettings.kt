package app.nightowl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Prefs
import app.nightowl.pair.Speech
import app.nightowl.sync.KoSync
import kotlinx.coroutines.launch

/** Settings → "Sync with KOReader & other apps". */
@Composable
fun KoSyncSettings() {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(s.koServer) }
    var user by remember { mutableStateOf(s.koUser) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val signedIn = s.koKey.isNotBlank() && s.koUser.isNotBlank()

    Text("Keeps your place in step with KOReader (Kobo, Kindle, PocketBook, Boox), Readest and any other app that " +
        "supports KOReader sync. Works for EPUB and PDF files: open the same file in both apps.",
        style = MaterialTheme.typography.bodySmall)
    if (signedIn) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sync as ${s.koUser}", Modifier.weight(1f))
            Switch(s.koOn, { v -> Prefs.update { it.copy(koOn = v) } })
        }
        Text(s.koServer, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { KoSync.pushSoon(); KoSync.pullRecentSoon(); UiEvents.snackbar.tryEmit("Syncing…") },
                enabled = s.koOn) { Text("Sync now") }
            TextButton(onClick = { KoSync.signOut(); pass = "" }) { Text("Sign out") }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(server, { server = it }, label = { Text("Sync server") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(user, { user = it.trim() }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun go(create: Boolean) {
                    busy = true; error = null
                    UiEvents.background.launch {
                        runCatching { KoSync.signIn(server, user, pass, create) }
                            .onSuccess { pass = ""; UiEvents.snackbar.tryEmit("KOReader sync is on"); KoSync.pushSoon(); KoSync.pullRecentSoon() }
                            .onFailure { error = it.message ?: "Couldn't reach the server" }
                        busy = false
                    }
                }
                Button(onClick = { go(false) }, enabled = !busy && user.isNotBlank() && pass.isNotBlank()) { Text("Sign in") }
                OutlinedButton(onClick = { go(true) }, enabled = !busy && user.isNotBlank() && pass.isNotBlank()) { Text("Create account") }
            }
            Text("Use the same server, username and password in KOReader (Tools → Progress sync). The free KOReader " +
                "server is filled in; you can use your own.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Settings → speech model used to switch between ebook and audiobook. */
@Composable
fun SpeechModelSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dl by Speech.download.collectAsStateWithLifecycle()
    var tick by remember { mutableStateOf(0) }
    val ready = remember(tick, dl) { Speech.isReady(ctx) }
    Text("Pair an ebook with its audiobook (in the reader's ⋮ menu, or the book icon on the player) to switch between " +
        "reading and listening at the same sentence. To find the exact sentence, Night Reader listens to a few seconds " +
        "of the audiobook on your phone, offline.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(when {
            dl != null -> "Downloading speech model… ${((dl ?: 0f) * 100).toInt()}%"
            ready -> "Speech model installed (${Speech.sizeOnDisk(ctx) / 1_000_000} MB)"
            else -> "Speech model not installed (40 MB, English)"
        }, Modifier.weight(1f))
        if (dl == null) {
            if (ready) TextButton(onClick = { Speech.deleteModel(ctx); tick++ }) { Text("Remove") }
            else TextButton(onClick = {
                UiEvents.background.launch {
                    runCatching { Speech.downloadModel(ctx) }.onFailure { UiEvents.snackbar.tryEmit("Download failed: ${it.message}") }
                    tick++
                }
            }) { Text("Download") }
        }
    }
}
