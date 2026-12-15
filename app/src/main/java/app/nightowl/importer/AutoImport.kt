package app.nightowl.importer

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.dropbox.DbxEntry
import app.nightowl.dropbox.DropboxClient
import app.nightowl.dropbox.DropboxSync
import app.nightowl.ui.UiEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Watched folders: anything new dropped into the chosen phone folders (or the Dropbox
 * inbox folder) is added to the library when the app opens.
 *
 * - Ebooks and comics: each file becomes a book.
 * - A sub-folder of audio files becomes one audiobook (played in name order).
 * - Single audio files (e.g. an .m4b) sitting directly in the folder each become a book.
 * - Each item is only ever imported once, so books you remove don't come back.
 */
object AutoImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private lateinit var sp: SharedPreferences
    private lateinit var app: Context
    private var lastRun = 0L

    fun init(context: Context) {
        app = context.applicationContext
        sp = app.getSharedPreferences("auto_import", Context.MODE_PRIVATE)
    }

    private fun seen(): MutableSet<String> {
        val arr = runCatching { JSONArray(sp.getString("seen", "[]")) }.getOrDefault(JSONArray())
        return HashSet<String>().apply { for (i in 0 until arr.length()) add(arr.getString(i)) }
    }

    private fun saveSeen(set: Set<String>) { sp.edit().putString("seen", JSONArray(set.toList()).toString()).apply() }

    /** Called whenever the app comes to the front. */
    fun runIfEnabled() {
        val s = Prefs.current
        if (!s.autoImport || (s.autoFolders.isEmpty() && !s.autoDropbox)) return
        if (System.currentTimeMillis() - lastRun < 60_000) return
        scope.launch { checkNow(manual = false) }
    }

    /** Scans the watched folders now. Returns how many books were added. */
    suspend fun checkNow(manual: Boolean): Int = withContext(Dispatchers.IO) {
        if (!running.compareAndSet(false, true)) return@withContext 0
        lastRun = System.currentTimeMillis()
        val added = ArrayList<Book>()
        val errors = ArrayList<String>()
        try {
            UiEvents.importing.value = true
            val seen = seen()
            val s = Prefs.current
            for (folder in s.autoFolders) runCatching { scanLocal(Uri.parse(folder), seen, added, errors) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it
                    errors.add("A watched folder can't be read. Choose it again in Settings.") }
            if (s.autoDropbox && DropboxClient.configured && DropboxClient.connected) runCatching {
                scanDropbox(s.autoDropboxPath, s.autoDropboxStream, seen, added, errors)
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it
                errors.add("Dropbox inbox: ${it.message ?: "couldn't be checked"}") }
            saveSeen(seen)
        } finally {
            UiEvents.importing.value = false
            running.set(false)
        }
        if (added.isNotEmpty()) {
            val names = added.take(3).joinToString(", ") { "“${it.title}”" } + if (added.size > 3) " and ${added.size - 3} more" else ""
            UiEvents.snackbar.tryEmit("Added ${added.size} new book${if (added.size == 1) "" else "s"}: $names")
        } else if (manual) {
            UiEvents.snackbar.tryEmit(if (errors.isEmpty()) "No new books found. ${lastSummary}".trim() else errors.first())
        }
        if (errors.isNotEmpty() && (added.isNotEmpty() || !manual)) UiEvents.snackbar.tryEmit(errors.take(2).joinToString("\n"))
        added.size
    }

    // ------------------------------------------------------------------ phone folders

    private fun alreadyInLibrary(uris: Collection<String>): Boolean {
        val set = uris.toHashSet()
        return Library.books.value.any { b -> b.source in set || b.tracks.any { it.uri in set } }
    }

    private fun scanLocal(tree: Uri, seen: MutableSet<String>, added: MutableList<Book>, errors: MutableList<String>) {
        val root = DocumentFile.fromTreeUri(app, tree) ?: return
        if (!root.canRead()) throw IllegalStateException("no access")
        val freshCutoff = System.currentTimeMillis() - 60_000 // skip files that may still be copying
        fun ext(f: DocumentFile) = (f.name ?: "").lowercase().let { n -> if (n.endsWith(".fb2.zip")) "fb2.zip" else n.substringAfterLast('.', "") }

        fun walk(dir: DocumentFile, depth: Int) {
            val kids = dir.listFiles()
            val audio = kids.filter { it.isFile && ext(it) in Formats.audio }
            if (depth > 0 && audio.isNotEmpty()) {
                // A folder of audio files = one audiobook
                val key = "local:${dir.uri}"
                val uris = audio.map { it.uri.toString() }
                if (key !in seen && audio.none { it.lastModified() > freshCutoff }) {
                    seen.add(key)
                    if (!alreadyInLibrary(uris)) runCatching {
                        val sorted = audio.sortedWith { a, b -> TextUtil.naturalCompare(a.name ?: "", b.name ?: "") }
                        val cover = kids.firstOrNull { it.isFile && ext(it) in Formats.image &&
                            (it.name ?: "").lowercase().let { n -> n.startsWith("cover") || n.startsWith("folder") || n.startsWith("front") } }
                            ?: kids.firstOrNull { it.isFile && ext(it) in Formats.image }
                        added.add(Importer.audioBook(app, sorted.map { it.uri to (it.name ?: "track") }, dir.name, folderCover = cover?.uri))
                    }.onFailure { errors.add("${dir.name}: ${it.message ?: "couldn't be added"}") }
                }
            } else if (depth == 0) {
                // Loose audio files in the watched folder itself: one book each
                audio.forEach { importSingle(it.uri, it.name ?: "audio", it.lastModified(), freshCutoff, seen, added, errors) }
            }
            kids.filter { it.isFile && (ext(it) in Formats.ebook || ext(it) in Formats.comic || ext(it) == "fb2.zip") }
                .forEach { importSingle(it.uri, it.name ?: "book", it.lastModified(), freshCutoff, seen, added, errors) }
            if (depth < 4) kids.filter { it.isDirectory }.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
    }

    private fun importSingle(uri: Uri, name: String, modified: Long, cutoff: Long, seen: MutableSet<String>,
                             added: MutableList<Book>, errors: MutableList<String>) {
        val key = "local:$uri"
        if (key in seen || modified > cutoff) return
        seen.add(key)
        if (alreadyInLibrary(listOf(uri.toString()))) return
        val r = Importer.importUris(app, listOf(uri))
        added.addAll(r.added)
        errors.addAll(r.errors)
    }

    // ------------------------------------------------------------------ Dropbox inbox

    @Volatile private var lastSummary = ""

    /** Marks an item done once it imports, or after it has failed twice (so a bad file doesn't nag forever). */
    private fun settle(seen: MutableSet<String>, key: String, ok: Boolean) {
        if (ok || "retry:$key" in seen) seen.add(key) else seen.add("retry:$key")
    }

    private suspend fun scanDropbox(path: String, stream: Boolean, seen: MutableSet<String>,
                                    added: MutableList<Book>, errors: MutableList<String>) {
        val trimmed = path.trim().trim('/')
        val clean = if (trimmed.isEmpty()) "" else "/$trimmed"   // "" = the whole Dropbox
        if (clean.isNotEmpty()) DropboxClient.createFolder(clean)
        val all = DropboxClient.listRecursive(clean)
        val usable = all.count { !it.folder && it.name.substringAfterLast('.', "").lowercase().let { e ->
            e in Formats.ebook || e in Formats.comic || e in Formats.audio } }
        lastSummary = "Dropbox folder ${clean.ifEmpty { "(whole Dropbox)" }}: $usable book or audio file${if (usable == 1) "" else "s"} found, all already in your library."
        val inLibrary = Library.books.value.mapNotNull { it.cloudKey }.toHashSet()
        fun ext(e: DbxEntry) = e.name.lowercase().let { n -> if (n.endsWith(".fb2.zip")) "fb2.zip" else n.substringAfterLast('.', "") }
        fun parentOf(e: DbxEntry) = e.path.substringBeforeLast('/', "")
        val files = all.filter { !it.folder }

        // Audio grouped by folder: sub-folders become audiobooks, loose files become one book each
        files.filter { ext(it) in Formats.audio }.groupBy { parentOf(it) }.forEach { (parent, audio) ->
            val isRoot = parent.equals(clean, ignoreCase = true)
            if (!isRoot) {
                val folder = all.firstOrNull { it.folder && it.path.equals(parent, ignoreCase = true) } ?: return@forEach
                val key = "dropbox:${folder.id}"
                if ("dbx:${folder.id}" in seen || key in inLibrary) return@forEach
                val siblings = files.filter { parentOf(it).equals(parent, ignoreCase = true) }
                runCatching {
                    val r = if (stream) DropboxSync.streamAudio(folder.name, key, audio, siblings)
                            else DropboxSync.importAudioFolder(folder, siblings)
                    added.addAll(r.added); errors.addAll(r.errors)
                    settle(seen, "dbx:${folder.id}", r.added.isNotEmpty())
                }.onFailure { settle(seen, "dbx:${folder.id}", false); errors.add("${folder.name}: ${it.message ?: "couldn't be added"}") }
            } else audio.forEach { f ->
                val key = "dropbox:${f.id}"
                if ("dbx:${f.id}" in seen || key in inLibrary) return@forEach
                runCatching {
                    val r = if (stream) DropboxSync.streamAudio(f.name.substringBeforeLast('.'), key, listOf(f), files)
                            else DropboxSync.importFile(f)
                    added.addAll(r.added); errors.addAll(r.errors)
                    settle(seen, "dbx:${f.id}", r.added.isNotEmpty())
                }.onFailure { settle(seen, "dbx:${f.id}", false) }.onFailure { errors.add("${f.name}: ${it.message ?: "couldn't be added"}") }
            }
        }
        // Ebooks and comics
        files.filter { ext(it) in Formats.ebook || ext(it) in Formats.comic || ext(it) == "fb2.zip" }.forEach { f ->
            if ("dbx:${f.id}" in seen || "dropbox:${f.id}" in inLibrary) return@forEach
            runCatching { DropboxSync.importFile(f) }
                .onSuccess { added.addAll(it.added); errors.addAll(it.errors); settle(seen, "dbx:${f.id}", it.added.isNotEmpty()) }
                .onFailure { settle(seen, "dbx:${f.id}", false); errors.add("${f.name}: ${it.message ?: "couldn't be added"}") }
        }
    }

    /** Lets the app keep reading a folder the user picked, across restarts. */
    fun keepAccess(tree: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun forget(tree: Uri) {
        runCatching { app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Folder name for display. */
    fun label(tree: String): String =
        runCatching { DocumentFile.fromTreeUri(app, Uri.parse(tree))?.name }.getOrNull()
            ?: Uri.decode(tree.substringAfterLast("%3A", tree.substringAfterLast('/')))
}
