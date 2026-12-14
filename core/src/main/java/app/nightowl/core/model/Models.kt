package app.nightowl.core.model

import org.json.JSONArray
import org.json.JSONObject

enum class BookKind { EBOOK, AUDIO, COMIC }

/** One audio file of an audiobook (a book may be split across many mp3 files). */
data class Track(val uri: String, val title: String, val durationMs: Long = 0L) {
    fun toJson() = JSONObject().put("uri", uri).put("title", title).put("dur", durationMs)
    companion object {
        fun fromJson(o: JSONObject) = Track(o.getString("uri"), o.optString("title"), o.optLong("dur"))
    }
}

/**
 * A point in a book.
 * EBOOK: chapter + paragraph + charOffset (within paragraph).
 * AUDIO: chapter = track index, positionMs inside that track.
 * COMIC: chapter = page index.
 */
data class Position(
    val chapter: Int = 0,
    val paragraph: Int = 0,
    val charOffset: Int = 0,
    val positionMs: Long = 0L,
) {
    fun toJson() = JSONObject().put("c", chapter).put("p", paragraph).put("o", charOffset).put("ms", positionMs)
    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) Position() else
            Position(o.optInt("c"), o.optInt("p"), o.optInt("o"), o.optLong("ms"))
    }
}

data class Bookmark(
    val id: Long,
    val position: Position,
    val label: String,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    /** 0 = plain bookmark, otherwise an ARGB highlight colour for the paragraph. */
    val highlightColor: Int = 0,
) {
    fun toJson() = JSONObject().put("id", id).put("pos", position.toJson()).put("label", label)
        .put("note", note).put("at", createdAt).put("hl", highlightColor)
    companion object {
        fun fromJson(o: JSONObject) = Bookmark(
            o.getLong("id"), Position.fromJson(o.optJSONObject("pos")), o.optString("label"),
            o.optString("note"), o.optLong("at"), o.optInt("hl"),
        )
    }
}

data class Book(
    val id: String,
    val title: String,
    val author: String = "",
    val format: String,
    val kind: BookKind,
    val source: String = "",
    val coverPath: String? = null,
    val chapterTitles: List<String> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val totalChars: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = 0L,
    val position: Position = Position(),
    val progress: Float = 0f,
    val finished: Boolean = false,
    val favorite: Boolean = false,
    val bookmarks: List<Bookmark> = emptyList(),
    val listenedMs: Long = 0L,
    val speed: Float = 0f,          // 0 = use global default
    val voice: String? = null,      // engine|voiceName, null = global default
    val onWatch: Boolean = false,
    /** When the reading position last changed (used to sync between devices). */
    val positionAt: Long = 0L,
    /** Cloud file this book came from, e.g. "dropbox:id:abc123". Used to sync progress. */
    val cloudKey: String? = null,
    /** When bookmarks/highlights last changed (for syncing). */
    val bookmarksAt: Long = 0L,
    /** EBOOK with recorded narration (tracks + sync.json): play the narrator instead of a voice. */
    val narrator: Boolean = true,
    /** The other half of a pair: an ebook's audiobook or an audiobook's ebook. */
    val companionId: String? = null,
    /** KOReader-compatible document id (partial MD5 of the original file). */
    val docHash: String? = null,
) {
    /** True for an ebook that came with its own recorded narration (EPUB 3 Media Overlays). */
    val hasNarration: Boolean get() = kind == BookKind.EBOOK && tracks.isNotEmpty()

    val totalDurationMs: Long get() = tracks.sumOf { it.durationMs }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("author", author).put("format", format)
        .put("kind", kind.name).put("source", source).put("cover", coverPath)
        .put("chapters", JSONArray(chapterTitles))
        .put("tracks", JSONArray().apply { tracks.forEach { put(it.toJson()) } })
        .put("chars", totalChars).put("added", addedAt).put("opened", lastOpenedAt)
        .put("pos", position.toJson()).put("progress", progress.toDouble())
        .put("finished", finished).put("fav", favorite)
        .put("bookmarks", JSONArray().apply { bookmarks.forEach { put(it.toJson()) } })
        .put("listened", listenedMs).put("speed", speed.toDouble()).put("voice", voice)
        .put("onWatch", onWatch).put("posAt", positionAt).put("cloud", cloudKey).put("bmAt", bookmarksAt)
        .put("narr", narrator).put("pair", companionId).put("hash", docHash)

    companion object {
        fun fromJson(o: JSONObject): Book {
            val ch = o.optJSONArray("chapters") ?: JSONArray()
            val tr = o.optJSONArray("tracks") ?: JSONArray()
            val bm = o.optJSONArray("bookmarks") ?: JSONArray()
            return Book(
                id = o.getString("id"),
                title = o.optString("title"),
                author = o.optString("author"),
                format = o.optString("format"),
                kind = runCatching { BookKind.valueOf(o.optString("kind")) }.getOrDefault(BookKind.EBOOK),
                source = o.optString("source"),
                coverPath = if (o.isNull("cover")) null else o.optString("cover"),
                chapterTitles = List(ch.length()) { ch.getString(it) },
                tracks = List(tr.length()) { Track.fromJson(tr.getJSONObject(it)) },
                totalChars = o.optLong("chars"),
                addedAt = o.optLong("added"),
                lastOpenedAt = o.optLong("opened"),
                position = Position.fromJson(o.optJSONObject("pos")),
                progress = o.optDouble("progress", 0.0).toFloat(),
                finished = o.optBoolean("finished"),
                favorite = o.optBoolean("fav"),
                bookmarks = List(bm.length()) { Bookmark.fromJson(bm.getJSONObject(it)) },
                listenedMs = o.optLong("listened"),
                speed = o.optDouble("speed", 0.0).toFloat(),
                voice = if (o.isNull("voice")) null else o.optString("voice"),
                onWatch = o.optBoolean("onWatch"),
                positionAt = o.optLong("posAt"),
                bookmarksAt = o.optLong("bmAt"),
                cloudKey = if (o.isNull("cloud")) null else o.optString("cloud").ifBlank { null },
                narrator = o.optBoolean("narr", true),
                companionId = if (o.isNull("pair")) null else o.optString("pair").ifBlank { null },
                docHash = if (o.isNull("hash")) null else o.optString("hash").ifBlank { null },
            )
        }
    }
}

data class Chapter(val title: String, val paragraphs: List<String>) {
    val charCount: Int get() = paragraphs.sumOf { it.length + 1 }
}

/** Parsed text of an ebook (or image page paths for comics). */
data class BookContent(val chapters: List<Chapter>, val pages: List<String> = emptyList()) {
    fun toJson(): JSONObject = JSONObject()
        .put("chapters", JSONArray().apply {
            chapters.forEach { c -> put(JSONObject().put("t", c.title).put("p", JSONArray(c.paragraphs))) }
        })
        .put("pages", JSONArray(pages))

    companion object {
        fun fromJson(o: JSONObject): BookContent {
            val ch = o.optJSONArray("chapters") ?: JSONArray()
            val pg = o.optJSONArray("pages") ?: JSONArray()
            return BookContent(
                List(ch.length()) { i ->
                    val c = ch.getJSONObject(i)
                    val ps = c.getJSONArray("p")
                    Chapter(c.optString("t"), List(ps.length()) { ps.getString(it) })
                },
                List(pg.length()) { pg.getString(it) },
            )
        }
    }
}
