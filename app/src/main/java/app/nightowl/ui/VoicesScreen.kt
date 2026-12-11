package app.nightowl.ui

import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.playback.VoiceCatalog
import app.nightowl.core.playback.VoiceInfo
import kotlinx.coroutines.launch
import java.util.Locale

private const val SAMPLE = "It was a quiet night, and the old house creaked softly as the story began."

@Composable
fun VoicesScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by Prefs.settings.collectAsStateWithLifecycle()
    val now by PlaybackHub.now.collectAsStateWithLifecycle()
    var voices by remember { mutableStateOf<List<VoiceInfo>?>(null) }
    var lang by remember { mutableStateOf(Locale.getDefault().language) }
    var naturalOnly by remember { mutableStateOf(true) }
    var offlineOnly by remember { mutableStateOf(false) }
    var favOnly by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    val book = now.bookId?.let { Library.get(it) }?.takeIf { it.kind == BookKind.EBOOK }
    var forBook by remember { mutableStateOf(false) }

    LaunchedEffect(reload) { voices = null; voices = VoiceCatalog.load(ctx) }

    val selectedKey = if (forBook && book?.voice != null) book.voice else "${s.ttsEngine}|${s.ttsVoice}"
    val list = voices.orEmpty().filter { v ->
        (lang == "*" || v.locale.language == lang) && (!naturalOnly || v.natural) && (!offlineOnly || !v.network) &&
            (!favOnly || v.key in s.favoriteVoices)
    }
    val languages = voices.orEmpty().map { it.locale.language }.distinct().sortedBy { Locale(it).displayLanguage }

    fun choose(v: VoiceInfo) {
        if (forBook && book != null) PlaybackHub.setVoiceForBook(v.key)
        else {
            Prefs.update { it.copy(ttsEngine = v.engine, ttsVoice = v.name) }
            PlaybackHub.settingsChanged()
        }
        if (!v.installed) runCatching {
            ctx.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(v.engine))
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Voices") },
            navigationIcon = { IconButton(onClick = { VoiceCatalog.stopPreview(); nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { TextButton(onClick = { reload++ }) { Text("Refresh") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Want more natural voices?", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Night Reader uses every text-to-speech engine on your phone. The most human-sounding free options:\n" +
                                "• VoxSherpa TTS — free, offline Kokoro voices, the most human-sounding (needs a fast phone).\n" +
                                "• Speech Services by Google — fast, good quality; download voices in its settings.\n" +
                                "After installing, tap Refresh.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openStore(ctx, "com.google.android.tts") }) { Text("Google voices") }
                            OutlinedButton(onClick = { openStoreSearch(ctx, "VoxSherpa TTS") }) { Text("VoxSherpa (Kokoro)") }
                            OutlinedButton(onClick = {
                                runCatching { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                            }) { Text("System TTS settings") }
                        }
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (book != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(!forBook, { forBook = false }, label = { Text("Default voice") })
                        Text("  ")
                        FilterChip(forBook, { forBook = true }, label = { Text("Only for “${book.title.take(22)}”") })
                    }
                    Text("Speed ${"%.2f".format(s.speed)}×  ·  Pitch ${"%.2f".format(s.pitch)}", style = MaterialTheme.typography.bodyMedium)
                    Slider(s.speed, { v -> Prefs.update { it.copy(speed = (v * 20).toInt() / 20f) } }, valueRange = 0.5f..3f,
                        onValueChangeFinished = { PlaybackHub.settingsChanged() })
                    Slider(s.pitch, { v -> Prefs.update { it.copy(pitch = (v * 20).toInt() / 20f) } }, valueRange = 0.6f..1.6f,
                        onValueChangeFinished = { PlaybackHub.settingsChanged() })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Smoother reading (fewer pauses)", style = MaterialTheme.typography.bodyMedium)
                            Text("Gives the voice a few sentences at a time, so it doesn't stop after each one.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        androidx.compose.material3.Switch(s.smoothSpeech, { v -> Prefs.update { it.copy(smoothSpeech = v) }; PlaybackHub.settingsChanged() })
                    }
                    Text("Extra pause between sentences: ${s.sentencePauseMs} ms", style = MaterialTheme.typography.bodyMedium)
                    Slider(s.sentencePauseMs.toFloat(), { v -> Prefs.update { it.copy(sentencePauseMs = (v / 50).toInt() * 50) } },
                        valueRange = 0f..1000f, onValueChangeFinished = { PlaybackHub.settingsChanged() })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(naturalOnly, { naturalOnly = !naturalOnly }, label = { Text("Natural only") })
                        FilterChip(offlineOnly, { offlineOnly = !offlineOnly }, label = { Text("Works offline") })
                        FilterChip(favOnly, { favOnly = !favOnly }, label = { Text("Favorites") })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(lang == "*", { lang = "*" }, label = { Text("All languages") })
                        languages.forEach { l ->
                            FilterChip(lang == l, { lang = l }, label = { Text(Locale(l).displayLanguage) })
                        }
                    }
                }
            }
            if (voices == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
            else if (list.isEmpty()) item {
                Text("No voices match. Try turning off “Natural only”, or install a voice engine above.", Modifier.padding(16.dp))
            }
            items(list, key = { it.key }) { v ->
                val selected = v.key == selectedKey
                ListItem(
                    modifier = Modifier.clickable { choose(v) },
                    leadingContent = { RadioButton(selected, { choose(v) }) },
                    headlineContent = { Text(v.label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) },
                    supportingContent = {
                        Text(listOfNotNull(
                            v.engineLabel,
                            if (v.natural) "Natural" else null,
                            if (v.network) "Needs internet" else "Offline",
                            if (!v.installed) "Tap to download" else null,
                        ).joinToString(" · "))
                    },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { scope.launch { VoiceCatalog.preview(ctx, v, SAMPLE, s.speed, s.pitch) } }) {
                                Icon(Icons.Default.PlayCircle, "Preview")
                            }
                            IconButton(onClick = {
                                Prefs.update { it.copy(favoriteVoices = if (v.key in it.favoriteVoices) it.favoriteVoices - v.key else it.favoriteVoices + v.key) }
                            }) {
                                Icon(if (v.key in s.favoriteVoices) Icons.Default.Star else Icons.Default.StarBorder, "Favorite",
                                    tint = if (v.key in s.favoriteVoices) MoonGold else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                )
            }
        }
    }
}

fun openStore(ctx: android.content.Context, pkg: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))) }
        .onFailure { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) }
}

fun openStoreSearch(ctx: android.content.Context, q: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$q&c=apps"))) }
        .onFailure { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$q&c=apps"))) }
}
