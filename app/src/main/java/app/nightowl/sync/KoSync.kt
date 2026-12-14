package app.nightowl.sync

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Position
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.sync.KoHash
import app.nightowl.ui.UiEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * KOReader progress sync ("kosync"), the open protocol shared by KOReader, Readest, CrossPoint and
 * self-hosted servers. Ebooks are matched by KOReader's document id (a fingerprint of the original
 * file), so the same EPUB or PDF stays in step across apps and e-readers.
 */
object KoSync {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val pushed = HashMap<String, Long>() // book id -> positionAt we last sent

    val ready get() = Prefs.current.let { it.koOn && it.koUser.isNotBlank() && it.koKey.isNotBlank() }

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        app = context.applicationContext
        if (Prefs.current.deviceId.isBlank()) Prefs.update { it.copy(deviceId = UUID.randomUUID().toString().replace("-", "").uppercase()) }
        scope.launch {
            Library.books
                .map { list -> list.filter { it.kind == BookKind.EBOOK }.associate { it.id to it.positionAt } }
                .distinctUntilChanged()
                .debounce(10_000)
                .collect { if (ready) runCatching { pushChanged() } }
        }
    }

    // ------------------------------------------------------------------ account

    class KoError(msg: String) : IOException(msg)

    private fun base() = Prefs.current.koServer.trim().trimEnd('/').ifBlank { "https://sync.koreader.rocks" }

    private fun call(method: String, path: String, body: JSONObject? = null, user: String? = null, key: String? = null,
                     server: String = base()): Pair<Int, String> {
        val c = URL(server.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/vnd.koreader.v1+json")
            if (user != null && key != null) { c.setRequestProperty("x-auth-user", user); c.setRequestProperty("x-auth-key", key) }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            return code to text
        } finally { c.disconnect() }
    }

    /** Signs in (or creates the account first when [create]). Saves the account on success. */
    suspend fun signIn(server: String, user: String, password: String, create: Boolean) = withContext(Dispatchers.IO) {
        val key = KoHash.md5(password)
        val srv = server.trim().trimEnd('/').ifBlank { "https://sync.koreader.rocks" }
        if (create) {
            val (code, _) = call("POST", "/users/create", JSONObject().put("username", user).put("password", key), server = srv)
            if (code == 402) throw KoError("That username is taken. If it's yours, use Sign in.")
            if (code !in 200..299) throw KoError("The server said no ($code). Registration may be closed on this server.")
        }
        val (code, _) = call("GET", "/users/auth", user = user, key = key, server = srv)
        if (code == 401) throw KoError("Wrong username or password")
        if (code !in 200..299) throw KoError("Couldn't sign in ($code)")
        Prefs.update { it.copy(koServer = srv, koUser = user, koKey = key, koOn = true) }
    }

    fun signOut() = Prefs.update { it.copy(koOn = false, koKey = "") }

    // ------------------------------------------------------------------ positions

    /** KOReader's id for a book's original file; worked out once (for books added before this feature too). */
    private fun hashOf(b: Book): String? {
        b.docHash?.let { return it }
        if (b.kind != BookKind.EBOOK) return null
        val h = runCatching {
            val pdf = File(Library.bookDir(b.id), "book.pdf")
            when {
                pdf.exists() -> KoHash.partialMd5(pdf)
                b.source.startsWith("content:") || b.source.startsWith("file:") ->
                    app.contentResolver.openInputStream(Uri.parse(b.source))?.let { KoHash.partialMd5(it) }
                else -> null
            }
        }.getOrNull() ?: return null
        Library.update(b.id, keepTimestamp = true) { it.copy(docHash = h) }
        return h
    }

    private fun xpointers(b: Book): List<List<String>>? = runCatching {
        val a = JSONArray(File(Library.bookDir(b.id), "xp.json").readText())
        List(a.length()) { i -> a.getJSONArray(i).let { r -> List(r.length()) { r.getString(it) } } }
    }.getOrNull()

    private fun pdfPages(b: Book): Int = runCatching {
        ParcelFileDescriptor.open(File(Library.bookDir(b.id), "book.pdf"), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { it.pageCount }
        }
    }.getOrDefault(0)

    private fun fraction(c: BookContent, pos: Position): Double {
        var before = 0L; var total = 0L
        c.chapters.forEachIndexed { ci, ch ->
            ch.paragraphs.forEachIndexed { pi, p ->
                if (ci < pos.chapter || (ci == pos.chapter && pi < pos.paragraph)) before += p.length + 1
                total += p.length + 1
            }
        }
        if (total == 0L) return 0.0
        return ((before + pos.charOffset).toDouble() / total).coerceIn(0.0, 1.0)
    }

    private fun positionAt(c: BookContent, f: Double): Position {
        val total = c.chapters.sumOf { ch -> ch.paragraphs.sumOf { it.length + 1L } }
        var left = (f.coerceIn(0.0, 1.0) * total).toLong()
        c.chapters.forEachIndexed { ci, ch ->
            ch.paragraphs.forEachIndexed { pi, p -> if (left < p.length + 1) return Position(ci, pi); left -= p.length + 1 }
        }
        return Position((c.chapters.size - 1).coerceAtLeast(0))
    }

    private fun progressString(b: Book, c: BookContent, pos: Position, pct: Double): String? {
        if (File(Library.bookDir(b.id), "book.pdf").exists()) {
            val pages = pdfPages(b).takeIf { it > 0 } ?: return null
            return (1 + (pct * (pages - 1)).toInt()).toString()
        }
        val xp = xpointers(b) ?: return null
        return xp.getOrNull(pos.chapter)?.let { it.getOrNull(pos.paragraph) ?: it.firstOrNull() }
    }

    private fun positionFrom(b: Book, c: BookContent, progress: String, pct: Double): Position {
        xpointers(b)?.let { xp ->
            val clean = progress.substringBefore("/text()").substringBefore(".0")
            xp.forEachIndexed { ci, list -> list.forEachIndexed { pi, x -> if (x == clean) return Position(ci, pi) } }
            // same section of the book: land on its first paragraph only if the percentage agrees roughly
        }
        return positionAt(c, pct)
    }

    suspend fun push(b: Book): Boolean = withContext(Dispatchers.IO) {
        if (!ready || b.kind != BookKind.EBOOK) return@withContext false
        val hash = hashOf(b) ?: return@withContext false
        val c = Library.loadContent(b.id) ?: return@withContext false
        val pct = fraction(c, b.position)
        val progress = progressString(b, c, b.position, pct) ?: return@withContext false
        val s = Prefs.current
        val (code, _) = call("PUT", "/syncs/progress", JSONObject()
            .put("document", hash).put("progress", progress).put("percentage", pct)
            .put("device", "Night Reader (${android.os.Build.MODEL})").put("device_id", s.deviceId),
            user = s.koUser, key = s.koKey)
        if (code == 401) { UiEvents.snackbar.tryEmit("KOReader sync: please sign in again in Settings"); signOut() }
        (code in 200..299).also { if (it) pushed[b.id] = b.positionAt }
    }

    private suspend fun pushChanged() = lock.withLock {
        Library.books.value.filter { it.kind == BookKind.EBOOK && it.positionAt > 0 && pushed[it.id] != it.positionAt }
            .sortedByDescending { it.positionAt }.take(5)
            .forEach { if (pushed[it.id] == null) pushed[it.id] = 0; runCatching { push(it) } }
    }

    /**
     * Fetches the newest position from other devices and moves this book there when it's newer.
     * Returns a short message, or null when nothing changed.
     */
    suspend fun pull(id: String, announce: Boolean = true): String? = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!ready) return@withContext null
            val b = Library.get(id)?.takeIf { it.kind == BookKind.EBOOK } ?: return@withContext null
            val hash = hashOf(b) ?: return@withContext null
            val s = Prefs.current
            val (code, text) = runCatching {
                call("GET", "/syncs/progress/" + URLEncoder.encode(hash, "UTF-8"), user = s.koUser, key = s.koKey)
            }.getOrNull() ?: return@withContext null
            if (code !in 200..299) return@withContext null
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext null
            if (!o.has("percentage") || o.optString("device_id") == s.deviceId) return@withContext null
            val when_ = o.optLong("timestamp") * 1000
            if (when_ in 1..b.positionAt) return@withContext null // ours is newer
            val c = Library.loadContent(b.id) ?: return@withContext null
            val pct = o.optDouble("percentage", 0.0)
            if (kotlin.math.abs(pct - fraction(c, b.position)) < 0.002) return@withContext null
            val pos = positionFrom(b, c, o.optString("progress"), pct)
            val device = o.optString("device").ifBlank { "another device" }
            withContext(Dispatchers.Main) {
                val playingThis = PlaybackHub.currentBookId == b.id && PlaybackHub.now.value.isPlaying
                if (playingThis) return@withContext null // never yank the book away mid-listen
                Library.update(b.id) { it.copy(position = pos, progress = pct.toFloat()) }
                pushed[b.id] = Library.get(b.id)?.positionAt ?: 0
                if (PlaybackHub.currentBookId == b.id) PlaybackHub.open(b.id, pos)
                val msg = "Synced from $device: ${(pct * 100).toInt()}%"
                if (announce) UiEvents.snackbar.tryEmit(msg)
                msg
            }
        }
    }

    /** On app start: check the few most recently read books. */
    fun pullRecentSoon() {
        if (!ready) return
        scope.launch {
            Library.books.value.filter { it.kind == BookKind.EBOOK }.sortedByDescending { it.lastOpenedAt }.take(3)
                .forEach { runCatching { pull(it.id) } }
        }
    }

    fun pullSoon(id: String) { if (ready) scope.launch { runCatching { pull(id) } } }
    fun pushSoon() { if (ready) scope.launch { runCatching { pushChanged() } } }
}
