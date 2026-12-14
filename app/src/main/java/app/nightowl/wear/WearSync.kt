package app.nightowl.wear

import android.content.Context
import app.nightowl.dropbox.DropboxSync
import app.nightowl.dropbox.DropboxClient
import app.nightowl.core.playback.StreamingDataSource
import android.net.Uri
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.wear.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import app.nightowl.core.model.SyncMap
import app.nightowl.core.model.Position
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** Phone side of the watch connection: publishes playback state and sends books to the watch. */
object WearSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _transfer = MutableStateFlow<String?>(null)
    val transfer: StateFlow<String?> = _transfer
    private lateinit var app: Context

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        app = context.applicationContext
        // Playback state -> watch
        scope.launch {
            combine(PlaybackHub.now, PlaybackHub.sleep) { n, s -> n to s }
                .map { (n, s) ->
                    listOf(n.bookId, n.title, n.chapterTitle, n.isPlaying, n.speed, (n.progress * 100).toInt(),
                        s.active, s.endOfChapter, s.remainingMs / 30_000)
                }
                .distinctUntilChanged()
                .debounce(400)
                .collect { publishNow() }
        }
        // Library list -> watch (so the watch can start any phone book)
        scope.launch {
            Library.books.map { list -> list.filter { it.kind != BookKind.COMIC }.map { Triple(it.id, it.title, it.progress) } }
                .distinctUntilChanged()
                .debounce(1500)
                .collect { publishLibrary() }
        }
    }

    private suspend fun publishNow() = runCatching {
        val n = PlaybackHub.now.value
        val s = PlaybackHub.sleep.value
        val req = PutDataMapRequest.create(WearPaths.NOW).apply {
            dataMap.putString("bookId", n.bookId ?: "")
            dataMap.putString("title", n.title)
            dataMap.putString("author", n.author)
            dataMap.putString("chapter", n.chapterTitle)
            dataMap.putBoolean("playing", n.isPlaying)
            dataMap.putFloat("speed", n.speed)
            dataMap.putFloat("progress", n.progress)
            dataMap.putBoolean("sleepActive", s.active)
            dataMap.putBoolean("sleepEoc", s.endOfChapter)
            dataMap.putLong("sleepEndsAt", if (s.active && !s.endOfChapter) System.currentTimeMillis() + s.remainingMs else 0L)
            dataMap.putLong("ts", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(app).putDataItem(req).await()
    }

    private suspend fun publishLibrary() = runCatching {
        val arr = JSONArray()
        Library.books.value.filter { it.kind != BookKind.COMIC }.sortedByDescending { maxOf(it.lastOpenedAt, it.addedAt) }.take(60)
            .forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("author", it.author)
                .put("progress", it.progress.toDouble()).put("audio", it.kind == BookKind.AUDIO)) }
        val req = PutDataMapRequest.create(WearPaths.LIBRARY).apply { dataMap.putString("json", arr.toString()) }
            .asPutDataRequest().setUrgent()
        Wearable.getDataClient(app).putDataItem(req).await()
    }

    /** Handles a command sent from the watch remote. Must run on the main thread. */
    fun handleCommand(cmd: String) {
        val parts = cmd.split(':', limit = 2)
        val arg = parts.getOrNull(1)
        when (parts[0]) {
            "play" -> PlaybackHub.play()
            "pause" -> PlaybackHub.pause()
            "toggle" -> PlaybackHub.toggle()
            "back" -> PlaybackHub.skipBack()
            "fwd" -> PlaybackHub.skipForward()
            "next" -> PlaybackHub.nextChapter()
            "prev" -> PlaybackHub.previousChapter()
            "speed" -> arg?.toFloatOrNull()?.let { PlaybackHub.setSpeed(it) }
            "sleep" -> when (arg) {
                "off" -> PlaybackHub.cancelSleepTimer()
                "eoc" -> PlaybackHub.startSleepEndOfChapter()
                "extend" -> PlaybackHub.extendSleep(5)
                else -> arg?.toIntOrNull()?.let { PlaybackHub.startSleepTimer(it) }
            }
            "open" -> arg?.let { PlaybackHub.open(it, autoplay = true) }
            "bookmark" -> PlaybackHub.addBookmark()
            "refresh" -> scope.launch { publishNow(); publishLibrary() }
        }
    }

    /**
     * Streams one file over its own channel. Only our output stream is closed: the watch
     * closes the channel once it has read everything, so nothing is cut off. Retries twice.
     */
    private suspend fun sendFile(channels: ChannelClient, nodeId: String, path: String, open: () -> InputStream?) {
        var lastError: Exception? = null
        repeat(3) { attempt ->
            try {
                val ch = channels.openChannel(nodeId, path).await()
                val out = channels.getOutputStream(ch).await()
                out.use { o -> open()?.use { it.copyTo(o, 64 * 1024) } }
                return
            } catch (e: Exception) {
                lastError = e
                delay(1500L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("send failed")
    }

    /** Copies a book (audio files, or the parsed text for ebooks) to every connected watch. */
    fun sendToWatch(context: Context, book: Book) {
        scope.launch {
            try {
                val connected = Wearable.getNodeClient(app).connectedNodes.await()
                if (connected.isEmpty()) { _transfer.value = "No watch connected. Check the watch is paired and nearby."; return@launch }
                // Prefer watches that advertise Night Reader; fall back to every connected watch
                val withApp = runCatching {
                    Wearable.getCapabilityClient(app)
                        .getCapability("night_reader_watch", CapabilityClient.FILTER_REACHABLE).await().nodes
                }.getOrDefault(emptySet())
                val nodes = withApp.ifEmpty { connected.toSet() }
                val channels = Wearable.getChannelClient(app)
                val dir = Library.bookDir(book.id)
                // what to send: name -> stream opener
                val files = ArrayList<Pair<String, () -> InputStream?>>()
                val meta = JSONObject(book.toJson().toString())
                // an ebook with a recording goes to the watch as an audiobook (the watch can't run big voices)
                val asAudio = book.hasNarration && book.narrator
                if (asAudio) {
                    meta.put("kind", BookKind.AUDIO.name)
                    meta.put("chapters", JSONArray(book.tracks.map { it.title }))
                    val clip = SyncMap.load(File(dir, "sync.json"))
                        ?.atText(book.position.chapter, book.position.paragraph, book.position.charOffset)
                    meta.put("pos", Position(chapter = clip?.track ?: 0, positionMs = clip?.beginMs ?: 0L).toJson())
                }
                when (if (asAudio) BookKind.AUDIO else book.kind) {
                    BookKind.AUDIO -> {
                        val tracks = JSONArray()
                        book.tracks.forEachIndexed { i, t ->
                            val name = "track%04d.%s".format(i, t.uri.substringAfterLast('#').substringAfterLast('.', "mp3").take(4).filter { it.isLetterOrDigit() }.ifEmpty { "mp3" })
                            files.add(name to {
                                if (StreamingDataSource.isCloud(t.uri))
                                    java.net.URL(DropboxClient.tempLinkBlocking(DropboxSync.idOf(t.uri))).openStream()
                                else context.contentResolver.openInputStream(Uri.parse(t.uri))
                            })
                            tracks.put(JSONObject(t.toJson().toString()).put("uri", name))
                        }
                        meta.put("tracks", tracks)
                    }
                    BookKind.EBOOK -> files.add("content.json" to { File(dir, "content.json").takeIf { it.exists() }?.inputStream() })
                    BookKind.COMIC -> { _transfer.value = "Comics can't be sent to the watch"; return@launch }
                }
                book.coverPath?.let { p -> files.add("cover.jpg" to { File(p).takeIf { it.exists() }?.inputStream() }) }
                for (node in nodes) {
                    files.forEachIndexed { i, (name, open) ->
                        _transfer.value = "Sending to ${node.displayName}: ${i + 1}/${files.size}"
                        sendFile(channels, node.id, "${WearPaths.FILE_PREFIX}${book.id}/$name", open)
                    }
                    sendFile(channels, node.id, "${WearPaths.DONE_PREFIX}${book.id}") { meta.toString().byteInputStream() }
                }
                Library.update(book.id) { it.copy(onWatch = true) }
                _transfer.value = "“${book.title}” is on your watch"
            } catch (e: Exception) {
                _transfer.value = "Couldn't send to watch. Make sure Night Reader is installed and up to date on the watch, " +
                    "open it once, then try again. (${e.message ?: e.javaClass.simpleName})"
            }
        }
    }
}
