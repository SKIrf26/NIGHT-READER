package app.nightowl.pair

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Position
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Open "Whispersync": keeps an ebook and a separately bought/ripped audiobook of the same title in step.
 * When you switch, a few seconds of the audiobook are recognised on the phone (offline) and found in the
 * ebook text. Every confirmed match is remembered, so later switches get faster and more precise.
 */
object PairSync {
    private const val MS_PER_WORD = 385.0      // typical narration, ~155 words a minute
    private const val SNIPPET_MS = 16_000L

    data class Found(val position: Position, val exact: Boolean)

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    // ------------------------------------------------------------------ pairing

    fun link(a: String, b: String) {
        val x = Library.get(a) ?: return; val y = Library.get(b) ?: return
        listOfNotNull(x.companionId, y.companionId).forEach { old -> Library.update(old, keepTimestamp = true) { it.copy(companionId = null) } }
        Library.update(a, keepTimestamp = true) { it.copy(companionId = b) }
        Library.update(b, keepTimestamp = true) { it.copy(companionId = a) }
    }

    fun unlink(id: String) {
        val b = Library.get(id) ?: return
        b.companionId?.let { o -> Library.update(o, keepTimestamp = true) { it.copy(companionId = null) } }
        Library.update(id, keepTimestamp = true) { it.copy(companionId = null) }
    }

    fun companionOf(b: Book): Book? = b.companionId?.let { Library.get(it) }

    /** Books that could be the other half of [b], best guess first. */
    fun candidates(b: Book): List<Pair<Book, Double>> {
        val want = if (b.kind == BookKind.AUDIO) BookKind.EBOOK else BookKind.AUDIO
        return Library.books.value.filter { it.kind == want && it.id != b.id }
            .map { it to similarity(b.title + " " + b.author, it.title + " " + it.author) }
            .sortedByDescending { it.second }
    }

    private fun tokens(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length > 1 && it !in setOf("the", "a", "an", "of", "and", "unabridged", "audiobook", "book", "edition", "mp3") }.toSet()

    fun similarity(a: String, b: String): Double {
        val x = tokens(a); val y = tokens(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return (x intersect y).size.toDouble() / (x union y).size
    }

    // ------------------------------------------------------------------ anchors

    private fun anchorFile(ebook: Book, audio: Book) = File(Library.bookDir(ebook.id), "pair-${audio.id}.json")

    private fun loadAnchors(ebook: Book, audio: Book): MutableList<Anchor> = runCatching {
        val a = JSONArray(anchorFile(ebook, audio).readText())
        MutableList(a.length()) { i -> a.getJSONArray(i).let { Anchor(it.getInt(0), it.getLong(1)) } }
    }.getOrElse { ArrayList() }

    private fun saveAnchors(ebook: Book, audio: Book, list: List<Anchor>) {
        // keep one anchor per ~minute of audio, newest wins
        val kept = list.sortedBy { it.ms }.distinctBy { it.ms / 60_000 }
        anchorFile(ebook, audio).writeText(JSONArray().apply { kept.forEach { put(JSONArray(listOf(it.word, it.ms))) } }.toString())
    }

    // ------------------------------------------------------------------ audio timeline

    internal fun durations(context: Context, audio: Book): LongArray = LongArray(audio.tracks.size) { i ->
        val t = audio.tracks[i]
        if (t.durationMs > 0) t.durationMs else runCatching {
            val m = MediaMetadataRetriever()
            try {
                if (t.uri.startsWith("file:")) m.setDataSource(Uri.parse(t.uri).path) else m.setDataSource(context, Uri.parse(t.uri))
                m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { m.release() }
        }.getOrDefault(0L)
    }

    internal fun global(d: LongArray, track: Int, ms: Long) = (0 until track.coerceIn(0, d.size)).sumOf { d[it] } + ms

    internal fun local(d: LongArray, g: Long): Pair<Int, Long> {
        var rest = g.coerceAtLeast(0)
        for (i in d.indices) { if (rest < d[i] || i == d.size - 1) return i to rest.coerceAtMost((d[i] - 500).coerceAtLeast(0)); rest -= d[i] }
        return 0 to 0L
    }

    // ------------------------------------------------------------------ recognition

    private var cached: Pair<String, TextIndex>? = null

    internal fun index(ebook: Book): TextIndex? {
        cached?.let { if (it.first == ebook.id) return it.second }
        val c = Library.loadContent(ebook.id) ?: return null
        return TextIndex(c).also { cached = ebook.id to it }
    }

    private fun hear(context: Context, audio: Book, d: LongArray, g: Long): List<Heard> {
        val (track, ms) = local(d, g)
        val pcm = AudioSnippet.decode(context, audio.tracks[track].uri, ms, SNIPPET_MS)
        if (pcm.size < AudioSnippet.RATE) return emptyList()
        return Speech.recognise(context, pcm, g)
    }

    /** Where in the ebook is the audiobook at ([track], [ms])? */
    suspend fun audioToText(context: Context, audio: Book, ebook: Book, track: Int, ms: Long): Found = withContext(Dispatchers.Default) {
        val idx = index(ebook) ?: return@withContext Found(ebook.position, false)
        val d = durations(context, audio)
        val total = d.sum()
        val anchors = loadAnchors(ebook, audio)
        val g = global(d, track, ms)
        val expected = TextIndex.estimateWord(g, idx.size, total, anchors)
        try {
            if (Speech.isReady(context)) {
                for (tryAt in listOf(g, g + 20_000, (g - 20_000).coerceAtLeast(0))) {
                    _status.value = "Listening to the audiobook to find your place…"
                    val a = idx.locate(hear(context, audio, d, tryAt), expected) ?: continue
                    anchors.add(a); saveAnchors(ebook, audio, anchors)
                    val w = (a.word - ((a.ms - g) / MS_PER_WORD).roundToLong().toInt()).coerceIn(0, idx.size - 1)
                    return@withContext Found(idx.positionOf(w), true)
                }
            }
            Found(idx.positionOf(expected), false)
        } finally { _status.value = null }
    }

    /** Where in the audiobook is ebook position [pos]? Returns Position(track, positionMs). */
    suspend fun textToAudio(context: Context, ebook: Book, audio: Book, pos: Position): Found = withContext(Dispatchers.Default) {
        val idx = index(ebook) ?: return@withContext Found(audio.position, false)
        val d = durations(context, audio)
        val total = d.sum()
        val anchors = loadAnchors(ebook, audio)
        val target = idx.wordAt(pos)
        var t = TextIndex.estimateMs(target, idx.size, total, anchors)
        var exact = false
        try {
            if (Speech.isReady(context)) {
                var misses = 0
                for (round in 0 until 5) {
                    _status.value = if (round == 0) "Listening to the audiobook to find your place…" else "Getting closer…"
                    val a = idx.locate(hear(context, audio, d, t), target)
                    if (a == null) {
                        if (++misses >= 2) break
                        t += 30_000 // music or credits here; try a little later
                        continue
                    }
                    anchors.add(a)
                    val diff = target - a.word
                    t = (a.ms + diff * MS_PER_WORD).toLong().coerceIn(0, (total - 1000).coerceAtLeast(0))
                    if (abs(diff) < 15) { exact = true; break }
                }
                saveAnchors(ebook, audio, anchors)
            }
            val (track, ms) = local(d, (t - 1500).coerceAtLeast(0)) // start just before the sentence
            Found(Position(chapter = track, positionMs = ms), exact)
        } finally { _status.value = null }
    }
}
