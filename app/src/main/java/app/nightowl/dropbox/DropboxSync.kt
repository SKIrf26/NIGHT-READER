package app.nightowl.dropbox

import android.content.Context
import app.nightowl.core.model.Bookmark
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Track
import app.nightowl.core.playback.StreamingDataSource
import android.net.Uri
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.Position
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.importer.Formats
import app.nightowl.importer.ImportResult
import app.nightowl.importer.Importer
import app.nightowl.importer.TextUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Imports books from Dropbox and keeps reading positions in sync between devices
 * through one small file in the user's Dropbox: /Night Reader/progress.json.
 */
object DropboxSync {
    private const val PROGRESS_FILE = "/Night Reader/progress.json"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private lateinit var app: Context

    private val _status = MutableStateFlow<String?>(null)
    /** Import / download progress text for the UI. */
    val status: StateFlow<String?> = _status
    private val _lastSync = MutableStateFlow(0L)
    val lastSync: StateFlow<Long> = _lastSync

    private val enabled get() = DropboxClient.configured && DropboxClient.connected && Prefs.current.dropboxSync

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        app = context.applicationContext
        DropboxClient.init(app)
        // Let the player stream "dropbox:" tracks through fresh download links
        StreamingDataSource.resolver = { uri -> DropboxClient.tempLinkBlocking(idOf(uri.toString())) }
        // Push whenever a Dropbox book's position changes (after things settle for a few seconds)
        scope.launch {
            Library.books
                .map { list -> list.filter { it.cloudKey != null }.associate { it.cloudKey to (it.positionAt to it.bookmarksAt) } }
                .distinctUntilChanged()
                .debounce(8_000)
                .collect { if (enabled) runCatching { sync() } }
        }
    }

    /** Called when the app opens or comes back to the front. */
    fun syncSoon() { if (enabled) scope.launch { runCatching { sync() } } }

    /** Pulls positions saved by your other devices, and saves this device's newer ones. */
    suspend fun sync(): Int = lock.withLock {
        if (!enabled) return 0
        val remote = runCatching { DropboxClient.readText(PROGRESS_FILE)?.let { JSONObject(it) } }.getOrNull() ?: JSONObject()
        var applied = 0
        var changed = false
        val nowPlayingId = PlaybackHub.currentBookId
        val playing = PlaybackHub.now.value.isPlaying
        for (b in Library.books.value.filter { it.cloudKey != null }) {
            val key = b.cloudKey!!
            val r = remote.optJSONObject(key)
            val rAt = r?.optLong("at") ?: 0L
            // Bookmarks & highlights: newest list wins
            val rBmAt = r?.optLong("bmAt") ?: 0L
            if (r != null && rBmAt > b.bookmarksAt + 2_000 && r.has("bm")) {
                val arr = r.getJSONArray("bm")
                val bms = List(arr.length()) { Bookmark.fromJson(arr.getJSONObject(it)) }
                Library.update(b.id, keepTimestamp = true) { it.copy(bookmarks = bms, bookmarksAt = rBmAt) }
                applied++
            } else if (b.bookmarksAt > rBmAt + 2_000) {
                val entry = r ?: JSONObject().also { remote.put(key, it) }
                entry.put("bmAt", b.bookmarksAt).put("bm", org.json.JSONArray().apply { b.bookmarks.forEach { put(it.toJson()) } })
                    .put("title", b.title)
                changed = true
            }
            when {
                r != null && rAt > b.positionAt + 2_000 -> {
                    // Another device is further along (more recent): take its position
                    if (b.id == nowPlayingId && playing) continue
                    val pos = Position.fromJson(r.optJSONObject("pos"))
                    Library.update(b.id, keepTimestamp = true) {
                        it.copy(position = pos, positionAt = rAt, progress = r.optDouble("progress", it.progress.toDouble()).toFloat(),
                            finished = it.finished || r.optBoolean("finished"))
                    }
                    if (b.id == nowPlayingId) withContext(Dispatchers.Main) { PlaybackHub.open(b.id, pos) }
                    applied++
                }
                b.positionAt > rAt + 2_000 -> {
                    val entry = remote.optJSONObject(key) ?: JSONObject().also { remote.put(key, it) }
                    entry
                        .put("at", b.positionAt).put("pos", b.position.toJson()).put("progress", b.progress.toDouble())
                        .put("finished", b.finished).put("title", b.title).put("device", android.os.Build.MODEL)
                    changed = true
                }
            }
        }
        if (changed) DropboxClient.writeText(PROGRESS_FILE, remote.toString(1))
        _lastSync.value = System.currentTimeMillis()
        applied
    }

    // ------------------------------------------------------------------ importing

    /** Downloads one ebook, comic or audio file and adds it to the library. */
    suspend fun importFile(entry: DbxEntry): ImportResult = withContext(Dispatchers.IO) {
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        val isAudio = ext in Formats.audio
        // Audio stays in app storage (it's played from there); other files only until imported
        val dir = if (isAudio) File(app.filesDir, "dropbox/${safe(entry.id)}") else File(app.cacheDir, "dropbox")
        val dest = File(dir, entry.name)
        try {
            DropboxClient.download(entry.id, dest) { done -> _status.value = "Downloading ${entry.name} · ${mb(done)} of ${mb(entry.size)}" }
            _status.value = "Adding ${entry.name}…"
            val r = Importer.importUris(app, listOf(Uri.fromFile(dest)))
            r.added.forEach { link(it, "dropbox:${entry.id}") }
            if (!isAudio || r.added.isEmpty()) dest.delete()
            r
        } finally {
            _status.value = null
        }
    }

    /** Downloads every audio file in a folder and makes one audiobook, played in name order. */
    suspend fun importAudioFolder(folder: DbxEntry, files: List<DbxEntry>, ordered: Boolean = false): ImportResult = withContext(Dispatchers.IO) {
        val audio = files.filter { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.audio }
            .let { l -> if (ordered) l else l.sortedWith { a, b -> TextUtil.naturalCompare(a.name, b.name) } }
        if (audio.isEmpty()) return@withContext ImportResult(emptyList(), listOf("No audio files in ${folder.name}"))
        val dir = File(app.filesDir, "dropbox/${safe(folder.id)}")
        val total = audio.sumOf { it.size }
        var before = 0L
        try {
            val local = audio.mapIndexed { i, f ->
                // numbered so files with the same name on different discs don't clash, and keep their order
                val dest = File(dir, if (ordered) "%04d_%s".format(i, f.name) else f.name)
                if (!(dest.exists() && dest.length() == f.size)) {
                    DropboxClient.download(f.id, dest) { done ->
                        _status.value = "Downloading ${folder.name}: file ${i + 1} of ${audio.size} · ${mb(before + done)} of ${mb(total)}"
                    }
                }
                before += f.size
                Uri.fromFile(dest) to f.name
            }
            _status.value = "Adding ${folder.name}…"
            val cover = files.firstOrNull { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.image &&
                it.name.lowercase().let { n -> n.startsWith("cover") || n.startsWith("folder") || n.startsWith("front") } }
                ?: files.firstOrNull { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.image }
            val coverFile = cover?.let { c -> File(dir, c.name).also { DropboxClient.download(c.id, it) } }
            val book = Importer.audioBook(app, local, folder.name, folderCover = coverFile?.let { Uri.fromFile(it) })
            link(book, "dropbox:${folder.id}")
            ImportResult(listOf(book), emptyList())
        } finally {
            _status.value = null
        }
    }

    /**
     * Adds everything under [folder], subfolders included: each ebook, comic or zip on its own, and each
     * folder of audio as one audiobook. Folders split into "CD 1 / CD 2", "Disc", "Part" become one book.
     */
    suspend fun importFolderTree(folder: DbxEntry, stream: Boolean): ImportResult = withContext(Dispatchers.IO) {
        _status.value = "Looking through ${folder.name}…"
        val all = try { DropboxClient.listRecursive(folder.path) } catch (e: Exception) {
            _status.value = null; return@withContext ImportResult(emptyList(), listOf("${folder.name}: ${e.message ?: "couldn't be listed"}"))
        }
        val files = all.filter { !it.folder }
        fun parent(e: DbxEntry) = e.path.substringBeforeLast('/', "")
        fun ext(e: DbxEntry) = e.name.lowercase().let { n -> if (n.endsWith(".fb2.zip")) "fb2.zip" else n.substringAfterLast('.', "") }
        val added = ArrayList<Book>(); val errors = ArrayList<String>()
        val audioByDir = files.filter { ext(it) in Formats.audio }.groupBy { parent(it) }
        // merge multi-disc folders into their parent
        val groups = LinkedHashMap<String, MutableList<DbxEntry>>()
        val discRe = Regex("(?i)^(cd|disc|disk|part|pt|vol|volume|book|teil|tome)?[\\s._-]*\\d+.*$")
        audioByDir.keys.sortedWith { a, b -> TextUtil.naturalCompare(a, b) }.forEach { dir ->
            val name = dir.substringAfterLast('/')
            val up = dir.substringBeforeLast('/', "")
            val siblingsAreDiscs = up.isNotEmpty() && up.length >= folder.path.length && discRe.matches(name) &&
                audioByDir.keys.count { it.substringBeforeLast('/', "") == up } >= 2 && audioByDir[up] == null
            val key = if (siblingsAreDiscs) up else dir
            groups.getOrPut(key) { ArrayList() }.addAll(audioByDir[dir]!!.sortedWith { a, b -> TextUtil.naturalCompare(a.name, b.name) })
        }
        val singles = files.filter { ext(it).let { e -> e in Formats.ebook || e in Formats.comic || e == "zip" || e == "fb2.zip" } }
        val total = groups.size + singles.size
        var n = 0
        for ((dir, audio) in groups) {
            n++
            val title = dir.substringAfterLast('/').ifBlank { folder.name }
            val f = DbxEntry(title, dir, all.firstOrNull { it.folder && it.path.equals(dir, true) }?.id ?: folder.id, true, 0)
            _status.value = "Adding $n of $total: $title"
            val inDir = files.filter { parent(it).startsWith(dir, ignoreCase = true) }
            val r = runCatching {
                if (stream) streamAudio(title, "dropbox:${f.id}", audio, inDir, ordered = true)
                else importAudioFolder(f, audio + inDir.filter { ext(it) in Formats.image }, ordered = true)
            }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it
                ImportResult(emptyList(), listOf("$title: ${it.message ?: "failed"}")) }
            added += r.added; errors += r.errors
        }
        for (e in singles) {
            n++
            _status.value = "Adding $n of $total: ${e.name}"
            val r = runCatching { importFile(e) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it
                ImportResult(emptyList(), listOf("${e.name}: ${it.message ?: "failed"}")) }
            added += r.added; errors += r.errors.map { if (it.startsWith(e.name)) it else "${e.name}: $it" }
        }
        _status.value = null
        if (total == 0) errors.add("No books, comics or audio files in ${folder.name}")
        ImportResult(added, errors)
    }

    /**
     * Adds audio files as one audiobook that plays straight from Dropbox (nothing is
     * downloaded up front; recently played audio is cached for smooth rewinding).
     */
    suspend fun streamAudio(title: String, key: String, files: List<DbxEntry>, all: List<DbxEntry>, ordered: Boolean = false): ImportResult = withContext(Dispatchers.IO) {
        val audio = files.filter { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.audio }
            .let { l -> if (ordered) l else l.sortedWith { a, b -> TextUtil.naturalCompare(a.name, b.name) } }
        if (audio.isEmpty()) return@withContext ImportResult(emptyList(), listOf("No audio files found"))
        try {
            var album: String? = null
            var artist: String? = null
            var art: ByteArray? = null
            val tracks = audio.mapIndexed { i, f ->
                _status.value = "Reading ${f.name} (${i + 1} of ${audio.size})…"
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(DropboxClient.tempLinkBlocking(f.id), HashMap())
                    val dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (album == null) album = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    if (artist == null) artist = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    if (art == null && i == 0) art = mmr.embeddedPicture
                    val t = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                    Track(cloudUri(f), t?.takeIf { it.isNotBlank() && audio.size > 1 } ?: f.name.substringBeforeLast('.'), dur)
                } catch (e: Exception) {
                    Track(cloudUri(f), f.name.substringBeforeLast('.'), 0L)
                } finally { runCatching { mmr.release() } }
            }
            if (art == null) {
                val cover = all.firstOrNull { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.image &&
                    it.name.lowercase().let { n -> n.startsWith("cover") || n.startsWith("folder") || n.startsWith("front") } }
                    ?: all.firstOrNull { !it.folder && it.name.substringAfterLast('.', "").lowercase() in Formats.image }
                if (cover != null && cover.size < 15_000_000) {
                    val tmp = File(app.cacheDir, "dbx-cover")
                    runCatching { DropboxClient.download(cover.id, tmp); art = tmp.readBytes() }
                    tmp.delete()
                }
            }
            val id = java.util.UUID.randomUUID().toString().replace("-", "").take(12)
            val dir = Library.bookDir(id)
            val book = Book(
                id = id, title = album?.takeIf { it.isNotBlank() } ?: title, author = artist ?: "",
                format = audio.first().name.substringAfterLast('.').uppercase(), kind = BookKind.AUDIO,
                source = key, coverPath = TextUtil.saveCover(art, dir),
                chapterTitles = tracks.map { it.title }, tracks = tracks,
            )
            Library.upsert(book)
            link(book, key)
            ImportResult(listOf(book), emptyList())
        } finally {
            _status.value = null
        }
    }

    /** "dropbox:id:abc#Chapter 1.mp3" — the name keeps the file type for players and speakers. */
    private fun cloudUri(f: DbxEntry) = "${StreamingDataSource.CLOUD_SCHEME}:${f.id}#${Uri.encode(f.name)}"

    /** The Dropbox file id inside a cloud uri. */
    fun idOf(uri: String): String = uri.substringAfter(':').substringBefore('#')

    /** Remembers which Dropbox item a book came from, and picks up any saved position for it. */
    private suspend fun link(book: Book, key: String) {
        Library.update(book.id, keepTimestamp = true) { it.copy(cloudKey = key, positionAt = 0L) }
        runCatching { sync() }
    }

    /** Frees the downloaded audio of a removed Dropbox book. */
    fun cleanup(book: Book) {
        val root = File(app.filesDir, "dropbox").absolutePath
        book.tracks.mapNotNull { Uri.parse(it.uri).path?.let { p -> File(p).parentFile } }
            .distinct().filter { it.absolutePath.startsWith(root) }.forEach { it.deleteRecursively() }
    }

    private fun safe(id: String) = id.filter { it.isLetterOrDigit() }.take(40)
    private fun mb(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} KB" else "%.1f MB".format(bytes / 1_000_000.0)
}
