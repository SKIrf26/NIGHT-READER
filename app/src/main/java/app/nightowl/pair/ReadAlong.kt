package app.nightowl.pair

import android.content.Context
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.model.SyncMap
import app.nightowl.core.playback.TextPrep
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Read-along for a paired ebook + audiobook (like Kindle's Immersion Reading).
 * Listens to the audiobook on the phone, a short stretch every ~45 s, finds the words in the ebook, and
 * works out when every sentence is spoken. The ebook then plays the audiobook's own narration with the
 * sentence highlighted, using the same sync map as narrated EPUBs.
 */
object ReadAlong {
    private const val WINDOW_MS = 15_000L
    private const val STRIDE_MS = 45_000L

    fun markerFile(ebook: Book) = File(Library.bookDir(ebook.id), "readalong.json")
    fun isSetUp(ebook: Book) = markerFile(ebook).exists() && ebook.hasNarration
    fun audioOf(ebook: Book): String? = runCatching { JSONObject(markerFile(ebook).readText()).optString("audio") }.getOrNull()

    /** Rough processing time on an average phone (the speech engine works through about a third of the audio). */
    fun estimateMs(context: Context, audio: Book): Long =
        PairSync.durations(context, audio).sum() / STRIDE_MS * 6_000

    /** Builds the sync map; [progress] gets 0..1. Throws with a readable message on failure. */
    suspend fun align(context: Context, ebook: Book, audio: Book, progress: (Float) -> Unit) {
        if (!Speech.isReady(context)) throw IOException("The speech model isn't downloaded. Get it in Settings → Ebook ⇄ audiobook switching.")
        val idx = PairSync.index(ebook) ?: throw IOException("This book's text couldn't be loaded")
        val content = Library.loadContent(ebook.id) ?: throw IOException("This book's text couldn't be loaded")
        val d = PairSync.durations(context, audio)
        val total = d.sum()
        if (total <= 0) throw IOException("Couldn't read the audiobook's length")

        // 1) listen: anchors of (text word ↔ audio time)
        val anchors = ArrayList<Anchor>()
        var expected = 0
        var t = 0L
        var misses = 0
        while (t < total) {
            coroutineContext.ensureActive()
            progress((t.toFloat() / total) * 0.95f)
            val (track, ms) = PairSync.local(d, t)
            val heard = runCatching {
                val pcm = AudioSnippet.decode(context, audio.tracks[track].uri, ms, WINDOW_MS)
                if (pcm.size < AudioSnippet.RATE) emptyList() else Speech.recognise(context, pcm, t)
            }.getOrElse { emptyList() }
            val found = alignWindow(idx, heard, expected)
            if (found.isNotEmpty()) { anchors.addAll(found); expected = found.last().word; misses = 0 } else misses++
            t += STRIDE_MS
        }
        val clean = monotonic(anchors)
        if (clean.size < 3 || clean.last().word - clean.first().word < idx.size / 10)
            throw IOException("The audiobook and the ebook don't seem to match (different edition or language?)")

        // 2) time every sentence by interpolating between anchors
        val aw = IntArray(clean.size) { clean[it].word }
        val am = LongArray(clean.size) { clean[it].ms }
        fun timeOf(word: Int): Long {
            var lo = 0; var hi = aw.size - 1
            while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (aw[m] <= word) lo = m else hi = m - 1 }
            val i = lo.coerceIn(0, aw.size - 2)
            val rate = (am[i + 1] - am[i]).toDouble() / (aw[i + 1] - aw[i]).coerceAtLeast(1)
            return (am[i] + (word - aw[i]) * rate).toLong().coerceIn(0, total - 1)
        }
        val clips = ArrayList<SyncMap.Clip>()
        content.chapters.forEachIndexed { ci, ch ->
            TextPrep.segment(ch, Locale.getDefault(), 0).forEach { seg ->
                val w0 = idx.wordAt(app.nightowl.core.model.Position(ci, seg.paragraph, seg.start))
                val w1 = idx.wordAt(app.nightowl.core.model.Position(ci, seg.paragraph, (seg.end - 1).coerceAtLeast(seg.start)))
                val g0 = timeOf(w0); val g1 = maxOf(timeOf(w1 + 1), g0 + 300)
                val (tr, b) = PairSync.local(d, g0)
                val e = b + (g1 - g0)
                clips.add(SyncMap.Clip(tr, b, e, ci, seg.paragraph, seg.start, seg.end))
            }
        }
        progress(0.99f)

        // 3) attach the audiobook's tracks to the ebook as its narration
        val dir = Library.bookDir(ebook.id)
        SyncMap(clips).save(File(dir, "sync.json"))
        markerFile(ebook).writeText(JSONObject().put("audio", audio.id).put("anchors", clean.size).put("at", System.currentTimeMillis()).toString())
        Library.update(ebook.id, keepTimestamp = true) { it.copy(tracks = audio.tracks, narrator = true) }
    }

    /** Removes read-along; the ebook goes back to being read by a voice. */
    fun remove(ebook: Book) {
        val dir = Library.bookDir(ebook.id)
        if (!markerFile(ebook).exists()) return
        markerFile(ebook).delete(); File(dir, "sync.json").delete()
        Library.update(ebook.id, keepTimestamp = true) { it.copy(tracks = emptyList()) }
    }

    /** Finds one recognised stretch in the text and pairs up as many of its words as possible. */
    internal fun alignWindow(idx: TextIndex, heard: List<Heard>, expected: Int): List<Anchor> {
        val start = idx.locate(heard, expected) ?: return emptyList()
        val h = heard.map { it.copy(word = TextIndex.norm(it.word)) }
        var j = h.indexOfFirst { it.ms == start.ms }.coerceAtLeast(0)
        var i = start.word
        val out = ArrayList<Anchor>()
        while (j < h.size && i < idx.size) {
            if (h[j].word == idx.words[i]) { out.add(Anchor(i, h[j].ms)); i++; j++; continue }
            // small slips: a misheard, skipped or extra word
            var moved = false
            for (k in 1..3) {
                if (i + k < idx.size && h[j].word == idx.words[i + k]) { i += k; moved = true; break }
                if (j + k < h.size && h[j + k].word == idx.words[i]) { j += k; moved = true; break }
            }
            if (!moved) { i++; j++ }
        }
        return if (out.size >= 4) out else emptyList()
    }

    /** Keeps the largest set of anchors that move forward in both text and time (drops stray matches). */
    internal fun monotonic(a: List<Anchor>): List<Anchor> {
        val s = a.sortedBy { it.ms }
        if (s.isEmpty()) return s
        val tails = IntArray(s.size); val prev = IntArray(s.size) { -1 }; var len = 0
        for (i in s.indices) {
            var lo = 0; var hi = len
            while (lo < hi) { val m = (lo + hi) ushr 1; if (s[tails[m]].word < s[i].word) lo = m + 1 else hi = m }
            if (lo > 0) prev[i] = tails[lo - 1]
            tails[lo] = i
            if (lo == len) len++
        }
        val out = ArrayList<Anchor>(len)
        var k = tails[len - 1]
        while (k >= 0) { out.add(s[k]); k = prev[k] }
        out.reverse()
        return out.distinctBy { it.ms }
    }
}
