package app.nightowl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.data.PronunciationRule
import app.nightowl.core.playback.PlaybackHub

@Composable
fun SettingsScreen(nav: NavController) {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val books by Library.books.collectAsStateWithLifecycle()
    var addRule by remember { mutableStateOf(false) }

    fun set(change: (app.nightowl.core.data.Settings) -> app.nightowl.core.data.Settings) {
        Prefs.update(change); PlaybackHub.settingsChanged()
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Section("Look")
            LookPicker()

            OutlinedButton(onClick = { nav.navigate("reading") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text("Reading settings: page turning, taps, fonts, colours, full screen")
            }

            Section("Falling asleep")
            Text("Default sleep timer: ${s.sleepDefaultMin} min")
            Slider(s.sleepDefaultMin.toFloat(), { v -> set { it.copy(sleepDefaultMin = v.toInt()) } }, valueRange = 5f..120f)
            Text("Fade out over the last ${s.sleepFadeSec} s")
            Slider(s.sleepFadeSec.toFloat(), { v -> set { it.copy(sleepFadeSec = v.toInt()) } }, valueRange = 0f..120f)
            Text("Rewind after the timer stops: ${s.rewindAfterSleepSec} s")
            Slider(s.rewindAfterSleepSec.toFloat(), { v -> set { it.copy(rewindAfterSleepSec = (v / 15).toInt() * 15) } }, valueRange = 0f..600f)
            Toggle("Shake phone to restart the timer", s.shakeToExtend) { v -> set { it.copy(shakeToExtend = v) } }
            Toggle("Bedtime mode: start the timer automatically at night", s.bedtimeAuto) { v -> set { it.copy(bedtimeAuto = v) } }
            if (s.bedtimeAuto) {
                Text("From ${s.bedtimeStartHour}:00 to ${s.bedtimeEndHour}:00")
                Slider(s.bedtimeStartHour.toFloat(), { v -> set { it.copy(bedtimeStartHour = v.toInt()) } }, valueRange = 0f..23f, steps = 22)
                Slider(s.bedtimeEndHour.toFloat(), { v -> set { it.copy(bedtimeEndHour = v.toInt()) } }, valueRange = 0f..23f, steps = 22)
            }

            Section("Audiobook playback")
            Text("Skip back")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 15, 30, 60).forEach { n -> FilterChip(s.skipBackSec == n, { set { it.copy(skipBackSec = n) } }, label = { Text("${n}s") }) }
            }
            Text("Skip forward")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 15, 30, 60, 120).forEach { n -> FilterChip(s.skipForwardSec == n, { set { it.copy(skipForwardSec = n) } }, label = { Text("${n}s") }) }
            }
            Toggle("Smart rewind after a long pause", s.smartRewind) { v -> set { it.copy(smartRewind = v) } }
            Toggle("Skip silence", s.skipSilence) { v -> set { it.copy(skipSilence = v) } }
            Text("Volume boost: ${listOf("Off", "Low", "Medium", "High")[s.volumeBoost.coerceIn(0, 3)]}")
            Slider(s.volumeBoost.toFloat(), { v -> set { it.copy(volumeBoost = v.toInt()) } }, valueRange = 0f..3f, steps = 2)

            Section("Read-aloud text")
            Toggle("Skip footnote numbers like [12]", s.skipFootnotes) { v -> set { it.copy(skipFootnotes = v) } }
            Toggle("Say “link” instead of reading web addresses", s.skipUrls) { v -> set { it.copy(skipUrls = v) } }
            Text("Pronunciation fixes", style = MaterialTheme.typography.titleSmall)
            Text("Teach the voice how to say names or words it gets wrong.", style = MaterialTheme.typography.bodySmall)
            s.rules.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("“${r.find}” → “${r.replace}”", Modifier.weight(1f))
                    IconButton(onClick = { set { st -> st.copy(rules = st.rules.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Default.Delete, "Delete") }
                }
            }
            OutlinedButton(onClick = { addRule = true }) { Text("Add a fix") }

            Section("Library")
            val totalListened = books.sumOf { it.listenedMs }
            Text("${books.size} books · ${books.count { it.finished }} finished · listened ${formatMs(totalListened)} in total")
            Toggle("Keep screen on while reading", s.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
            Toggle("Keep playing after I close the app", s.keepPlayingAfterClose) { v -> set { it.copy(keepPlayingAfterClose = v) } }
            Text("Off: backing out of Night Reader or swiping it away stops the book. Turning the screen off or going " +
                "to another app never stops it.", style = MaterialTheme.typography.bodySmall)

            Section("Captions")
            Toggle("Show captions while a book is read aloud", s.captionsOn) { v -> set { it.copy(captionsOn = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Small", "Medium", "Large").forEachIndexed { i, n ->
                    FilterChip(selected = s.captionSize == i, onClick = { set { it.copy(captionSize = i) } }, label = { Text(n) })
                }
            }
            TextButton(onClick = { set { it.copy(captionLift = 0) } }) { Text("Move captions back to the bottom") }
            Text("Shows the sentence being spoken with the current word highlighted. Use the CC button in the reader, " +
                "or the CC pill in the corner of any screen, to turn them on or off. Drag the ≡ handle to move the box.",
                style = MaterialTheme.typography.bodySmall)

            Section("Auto-import")
            AutoImportSettings(onChooseDropboxFolder = { nav.navigate("dropbox") })

            Section("Dropbox")
            Text("Add books from Dropbox (Library → Add → From Dropbox). Books added that way remember where you left off " +
                "across all your phones.", style = MaterialTheme.typography.bodySmall)
            Toggle("Sync reading position through Dropbox", s.dropboxSync) { v -> set { it.copy(dropboxSync = v) } }
            DropboxSettingsSection()

            Section("Sync with KOReader & other apps")
            KoSyncSettings()

            Section("Ebook ⇄ audiobook switching")
            SpeechModelSettings()

            Section("Wear OS")
            Text("Your phone's playback appears automatically on a paired watch. Install Night Reader on the watch " +
                "(from the Play Store on the watch) for a full remote with sleep timer, and to listen without your phone " +
                "using Bluetooth headphones — use “Send to watch” on any book.", style = MaterialTheme.typography.bodySmall)
            Text("\nNight Reader 1.0 · made for friends", style = MaterialTheme.typography.bodySmall)
            Text("\n")
        }
    }

    if (addRule) {
        var find by remember { mutableStateOf("") }
        var rep by remember { mutableStateOf("") }
        var whole by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { addRule = false },
            title = { Text("Pronunciation fix") },
            text = {
                Column {
                    OutlinedTextField(find, { find = it }, label = { Text("When the text says") }, singleLine = true)
                    OutlinedTextField(rep, { rep = it }, label = { Text("Say instead") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(whole, { whole = it }); Text("Whole words only") }
                }
            },
            confirmButton = { TextButton(onClick = {
                if (find.isNotBlank()) set { it.copy(rules = it.rules + PronunciationRule(find.trim(), rep, whole)) }
                addRule = false
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { addRule = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 8.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange)
    }
}
