package app.nightowl.core.model

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Links a book's text to recorded narration, sentence by sentence.
 * Built from an EPUB 3 "Media Overlay" (the open W3C standard that Storyteller, Syncabook and
 * publishers use for read-along books).
 *
 * [track] is an index into the book's narration tracks; times are in ms within that file.
 * Text spans are chapter / paragraph / char offsets in the parsed [BookContent].
 */
class SyncMap(clipsIn: List<Clip>) {
    data class Clip(
        val track: Int, val beginMs: Long, val endMs: Long,
        val chapter: Int, val paragraph: Int, val start: Int, val end: Int,
    )

    /** In reading order. */
    val byText: List<Clip> = clipsIn.sortedWith(compareBy({ it.chapter }, { it.paragraph }, { it.start }))
    /** In listening order. */
    private val byAudio: List<Clip> = clipsIn.sortedWith(compareBy({ it.track }, { it.beginMs }))

    val isEmpty get() = byText.isEmpty()

    /** The sentence being spoken at [ms] into narration file [track]. */
    fun atAudio(track: Int, ms: Long): Clip? {
        if (byAudio.isEmpty()) return null
        var lo = 0; var hi = byAudio.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = byAudio[mid]
            if (c.track < track || (c.track == track && c.beginMs <= ms)) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (ans < 0) return byAudio.firstOrNull { it.track == track }
        val c = byAudio[ans]
        return if (c.track == track) c else byAudio.firstOrNull { it.track == track } ?: c
    }

    /** The clip covering (or last before) a text position. */
    fun atText(chapter: Int, paragraph: Int, offset: Int = 0): Clip? {
        if (byText.isEmpty()) return null
        var lo = 0; var hi = byText.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = byText[mid]
            val le = c.chapter < chapter || (c.chapter == chapter && (c.paragraph < paragraph ||
                (c.paragraph == paragraph && c.start <= offset)))
            if (le) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return if (ans < 0) byText.first() else byText[ans]
    }

    /** First clip at or after a text position (used for "next paragraph / chapter"). */
    fun firstFrom(chapter: Int, paragraph: Int): Clip? = byText.firstOrNull {
        it.chapter > chapter || (it.chapter == chapter && it.paragraph >= paragraph)
    }

    fun toJson(): JSONObject = JSONObject().put("v", 1).put("c", JSONArray().apply {
        byText.forEach { c -> put(JSONArray(listOf(c.track, c.beginMs, c.endMs, c.chapter, c.paragraph, c.start, c.end))) }
    })

    fun save(file: File) { file.parentFile?.mkdirs(); file.writeText(toJson().toString()) }

    companion object {
        fun fromJson(o: JSONObject): SyncMap {
            val a = o.optJSONArray("c") ?: JSONArray()
            return SyncMap(List(a.length()) { i ->
                val r = a.getJSONArray(i)
                Clip(r.getInt(0), r.getLong(1), r.getLong(2), r.getInt(3), r.getInt(4), r.getInt(5), r.getInt(6))
            })
        }
        fun load(file: File): SyncMap? = runCatching { if (file.exists()) fromJson(JSONObject(file.readText())) else null }.getOrNull()

        /** SMIL clock values: "1:02:03.5", "02:03.5", "12.5s", "500ms", "3min", "1.2h", "12.5". */
        fun parseClock(v: String?): Long? {
            val s = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching {
                when {
                    s.contains(':') -> {
                        val parts = s.split(':')
                        var sec = 0.0
                        parts.forEach { sec = sec * 60 + it.toDouble() }
                        (sec * 1000).toLong()
                    }
                    s.endsWith("ms") -> s.dropLast(2).toDouble().toLong()
                    s.endsWith("min") -> (s.dropLast(3).toDouble() * 60_000).toLong()
                    s.endsWith("h") -> (s.dropLast(1).toDouble() * 3_600_000).toLong()
                    s.endsWith("s") -> (s.dropLast(1).toDouble() * 1000).toLong()
                    else -> (s.toDouble() * 1000).toLong()
                }
            }.getOrNull()
        }
    }
}
