package app.nightowl.core.data

import android.content.Context
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stores the book list as JSON in app storage and caches parsed book text. */
object Library {
    private lateinit var root: File
    private val _books = MutableStateFlow<List<Book>>(emptyList())
    val books: StateFlow<List<Book>> = _books
    private val contentCache = object : LinkedHashMap<String, BookContent>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BookContent>?) = size > 3
    }

    @Synchronized
    fun init(context: Context) {
        if (::root.isInitialized) return
        root = context.applicationContext.filesDir
        val f = File(root, "library.json")
        if (f.exists()) runCatching {
            val arr = JSONArray(f.readText())
            _books.value = List(arr.length()) { Book.fromJson(arr.getJSONObject(it)) }
        }
    }

    fun bookDir(id: String): File = File(root, "books/$id").apply { mkdirs() }

    fun get(id: String): Book? = _books.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(book: Book) {
        val list = _books.value.toMutableList()
        val i = list.indexOfFirst { it.id == book.id }
        if (i >= 0) list[i] = book else list.add(book)
        _books.value = list
        persist()
    }

    /**
     * Changes a book. When its reading position changes, the time is recorded so the
     * newest position wins when syncing between devices (unless [keepTimestamp]).
     */
    @Synchronized
    fun update(id: String, keepTimestamp: Boolean = false, change: (Book) -> Book) {
        val b = get(id) ?: return
        var n = change(b)
        if (!keepTimestamp && n.position != b.position) n = n.copy(positionAt = System.currentTimeMillis())
        if (!keepTimestamp && n.bookmarks != b.bookmarks) n = n.copy(bookmarksAt = System.currentTimeMillis())
        upsert(n)
    }

    @Synchronized
    fun remove(id: String) {
        _books.value = _books.value.filterNot { it.id == id }
        File(root, "books/$id").deleteRecursively()
        synchronized(contentCache) { contentCache.remove(id) }
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        _books.value.forEach { arr.put(it.toJson()) }
        val tmp = File(root, "library.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(File(root, "library.json"))
    }

    fun saveContent(id: String, content: BookContent) {
        File(bookDir(id), "content.json").writeText(content.toJson().toString())
        synchronized(contentCache) { contentCache[id] = content }
    }

    fun loadContent(id: String): BookContent? {
        synchronized(contentCache) { contentCache[id]?.let { return it } }
        val f = File(root, "books/$id/content.json")
        if (!f.exists()) return null
        val c = runCatching { BookContent.fromJson(JSONObject(f.readText())) }.getOrNull() ?: return null
        synchronized(contentCache) { contentCache[id] = c }
        return c
    }
}
