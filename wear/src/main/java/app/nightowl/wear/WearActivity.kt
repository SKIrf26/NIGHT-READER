package app.nightowl.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Watch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import app.nightowl.core.data.Library
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import kotlinx.coroutines.delay

private val Gold = Color(0xFFF5D98B)

class WearActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneLink.start(this)
        setContent { MaterialTheme { WearNav() } }
    }

    override fun onDestroy() {
        PhoneLink.stop()
        super.onDestroy()
    }
}

@Composable
private fun WearNav() {
    val nav = rememberSwipeDismissableNavController()
    SwipeDismissableNavHost(nav, startDestination = "home") {
        composable("home") { Home(nav) }
        composable("remote") { Remote(nav) }
        composable("phonebooks") { PhoneBooks(nav) }
        composable("watchbooks") { WatchBooks(nav) }
        composable("watchplayer") { WatchPlayer(nav) }
        composable("sleep/{target}") { SleepScreen(nav, it.arguments?.getString("target") ?: "phone") }
    }
}

@Composable
private fun Screen(content: androidx.wear.compose.foundation.lazy.ScalingLazyListScope.() -> Unit) {
    Scaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun NavChip(label: String, secondary: String?, icon: ImageVector, onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = { if (secondary != null) Text(secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        icon = { Icon(icon, null) },
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Home(nav: NavHostController) {
    val phone by PhoneLink.now.collectAsStateWithLifecycle()
    val connected by PhoneLink.connected.collectAsStateWithLifecycle()
    val books by Library.books.collectAsStateWithLifecycle()
    val watchNow by PlaybackHub.now.collectAsStateWithLifecycle()
    Screen {
        item { Text("Night Reader", color = Gold, modifier = Modifier.padding(top = 24.dp)) }
        if (watchNow.bookId != null) item {
            NavChip("Playing on watch", watchNow.title, Icons.Default.Watch) { nav.navigate("watchplayer") }
        }
        item {
            NavChip("Phone remote",
                if (!connected) "Phone not connected" else phone.title.ifBlank { "Nothing playing" },
                Icons.Default.PhoneAndroid) { nav.navigate("remote") }
        }
        item { NavChip("On this watch", "${books.size} book${if (books.size == 1) "" else "s"}", Icons.Default.Headphones) { nav.navigate("watchbooks") } }
        item {
            val target = if (watchNow.isPlaying) "watch" else "phone"
            NavChip("Sleep timer", "for the $target", Icons.Default.Bedtime) { nav.navigate("sleep/$target") }
        }
    }
}

@Composable
private fun Controls(playing: Boolean, onBack: () -> Unit, onToggle: () -> Unit, onFwd: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onBack, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
            Icon(Icons.Default.FastRewind, "Back")
        }
        Button(onClick = onToggle, modifier = Modifier.size(ButtonDefaults.LargeButtonSize)) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause")
        }
        Button(onClick = onFwd, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
            Icon(Icons.Default.FastForward, "Forward")
        }
    }
}

@Composable
private fun ChapterRow(onPrev: () -> Unit, onNext: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactChip(onClick = onPrev, icon = { Icon(Icons.Default.SkipPrevious, "Previous chapter") }, colors = ChipDefaults.secondaryChipColors())
        CompactChip(onClick = onNext, icon = { Icon(Icons.Default.SkipNext, "Next chapter") }, colors = ChipDefaults.secondaryChipColors())
    }
}

@Composable
private fun sleepLabel(active: Boolean, eoc: Boolean, endsAt: Long): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active) { while (active) { delay(1000); now = System.currentTimeMillis() } }
    if (!active) return "Sleep timer"
    if (eoc) return "Stops at chapter end"
    val left = ((endsAt - now) / 1000).coerceAtLeast(0)
    return "Sleep in %d:%02d".format(left / 60, left % 60)
}

@Composable
private fun Remote(nav: NavHostController) {
    val p by PhoneLink.now.collectAsStateWithLifecycle()
    val connected by PhoneLink.connected.collectAsStateWithLifecycle()
    Screen {
        item {
            Text(if (!connected) "Phone not connected" else p.title.ifBlank { "Nothing playing" },
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 24.dp, start = 12.dp, end = 12.dp))
        }
        item { Text(p.chapter, color = Gold, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.caption2) }
        item { Controls(p.playing, { PhoneLink.send("back") }, { PhoneLink.send(if (p.bookId.isBlank()) "play" else "toggle") }, { PhoneLink.send("fwd") }) }
        item { ChapterRow({ PhoneLink.send("prev") }, { PhoneLink.send("next") }) }
        item {
            NavChip(sleepLabel(p.sleepActive, p.sleepEoc, p.sleepEndsAt), null, Icons.Default.Bedtime) { nav.navigate("sleep/phone") }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactChip(onClick = { PhoneLink.send("speed:${"%.2f".format((p.speed - 0.1f).coerceAtLeast(0.5f))}") }, label = { Text("−") })
                Text("${"%.1f".format(p.speed)}×")
                CompactChip(onClick = { PhoneLink.send("speed:${"%.2f".format((p.speed + 0.1f).coerceAtMost(3.5f))}") }, label = { Text("+") })
            }
        }
        item { NavChip("Choose a book", "from your phone", Icons.AutoMirrored.Filled.MenuBook) { nav.navigate("phonebooks") } }
        item { CompactChip(onClick = { PhoneLink.send("bookmark") }, label = { Text("Bookmark here") }) }
    }
}

@Composable
private fun PhoneBooks(nav: NavHostController) {
    val books by PhoneLink.books.collectAsStateWithLifecycle()
    Screen {
        item { Text("Phone library", color = Gold, modifier = Modifier.padding(top = 24.dp)) }
        if (books.isEmpty()) item { Text("Open Night Reader on your phone", textAlign = TextAlign.Center) }
        items(books) { b ->
            NavChip(b.title, "${(b.progress * 100).toInt()}% · ${if (b.audio) "audiobook" else "read aloud"}",
                if (b.audio) Icons.Default.Headphones else Icons.AutoMirrored.Filled.MenuBook) {
                PhoneLink.send("open:${b.id}")
                nav.popBackStack()
            }
        }
    }
}

@Composable
private fun WatchBooks(nav: NavHostController) {
    val books by Library.books.collectAsStateWithLifecycle()
    Screen {
        item { Text("On this watch", color = Gold, modifier = Modifier.padding(top = 24.dp)) }
        if (books.isEmpty()) item {
            Text("On your phone, long-press a book and choose “Send to watch”. Pair Bluetooth headphones to listen.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.caption2, modifier = Modifier.padding(8.dp))
        }
        items(books.filter { it.kind != BookKind.COMIC }) { b ->
            NavChip(b.title, "${(b.progress * 100).toInt()}%", if (b.kind == BookKind.AUDIO) Icons.Default.Headphones else Icons.AutoMirrored.Filled.MenuBook) {
                PlaybackHub.open(b.id, autoplay = true)
                nav.navigate("watchplayer")
            }
        }
    }
}

@Composable
private fun WatchPlayer(nav: NavHostController) {
    val n by PlaybackHub.now.collectAsStateWithLifecycle()
    val sleep by PlaybackHub.sleep.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { PlaybackHub.saveProgress() } }
    Screen {
        item { Text(n.title.ifBlank { "Nothing playing" }, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 24.dp, start = 12.dp, end = 12.dp)) }
        item { Text(n.chapterTitle, color = Gold, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.caption2) }
        item { Controls(n.isPlaying, { PlaybackHub.skipBack() }, { PlaybackHub.toggle() }, { PlaybackHub.skipForward() }) }
        item { ChapterRow({ PlaybackHub.previousChapter() }, { PlaybackHub.nextChapter() }) }
        item {
            val endsAt = System.currentTimeMillis() + sleep.remainingMs
            NavChip(sleepLabel(sleep.active, sleep.endOfChapter, endsAt), null, Icons.Default.Bedtime) { nav.navigate("sleep/watch") }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactChip(onClick = { PlaybackHub.setSpeed((n.speed - 0.1f).coerceAtLeast(0.5f)) }, label = { Text("−") })
                Text("${"%.1f".format(n.speed)}×")
                CompactChip(onClick = { PlaybackHub.setSpeed((n.speed + 0.1f).coerceAtMost(3.5f)) }, label = { Text("+") })
            }
        }
        item {
            CompactChip(onClick = {
                val id = n.bookId ?: return@CompactChip
                PlaybackHub.pause()
                Library.remove(id)
                nav.popBackStack()
            }, icon = { Icon(Icons.Default.Delete, null) }, label = { Text("Remove from watch") })
        }
    }
}

@Composable
private fun SleepScreen(nav: NavHostController, target: String) {
    fun act(cmd: String) {
        if (target == "phone") PhoneLink.send("sleep:$cmd")
        else when (cmd) {
            "off" -> PlaybackHub.cancelSleepTimer()
            "eoc" -> PlaybackHub.startSleepEndOfChapter()
            "extend" -> PlaybackHub.extendSleep(5)
            else -> cmd.toIntOrNull()?.let { PlaybackHub.startSleepTimer(it) }
        }
        nav.popBackStack()
    }
    Screen {
        item { Text("Sleep timer · $target", color = Gold, modifier = Modifier.padding(top = 24.dp)) }
        items(listOf(5, 10, 15, 20, 30, 45, 60, 90)) { m ->
            Chip(onClick = { act("$m") }, label = { Text("$m minutes") }, colors = ChipDefaults.primaryChipColors(), modifier = Modifier.fillMaxWidth())
        }
        item { Chip(onClick = { act("eoc") }, label = { Text("End of chapter") }, colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth()) }
        item { Chip(onClick = { act("extend") }, label = { Text("+5 minutes") }, colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth()) }
        item { Chip(onClick = { act("off") }, label = { Text("Turn off") }, colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth()) }
    }
}
