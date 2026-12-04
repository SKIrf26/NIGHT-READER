package app.nightowl.cast

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.Position
import app.nightowl.core.playback.Segment
import app.nightowl.core.playback.TextPrep
import app.nightowl.core.playback.TtsCursor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Turns ebook text into audio files a few minutes ahead of the listener, so it can be
 * streamed to a speaker that can't run the phone's voice engine.
 */
class TtsRenderer(
    private val context: Context,
    private val book: Book,
    private val content: BookContent,
    start: Position,
    /** Called on the main thread each time a new piece of audio is ready. */
    private val onReady: (Chunk) -> Unit,
    private val onError: (String) -> Unit,
) {
    data class Chunk(val index: Int, val chapter: Int, val fromSeg: Int, val toSeg: Int, val file: File, val title: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.cacheDir, "cast/${book.id}").apply { deleteRecursively(); mkdirs() }
    private val segCache = HashMap<Int, List<Segment>>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var tts: TextToSpeech? = null
    private var job: Job? = null

    private var nextChapter = start.chapter
    private var nextSeg = -1
    private val startPos = start
    val chunks = ArrayList<Chunk>()
    /** Index of the chunk the speaker is playing; rendering stays a few chunks ahead. */
    @Volatile var playingIndex = 0

    fun segments(chapter: Int): List<Segment> = synchronized(segCache) {
        segCache.getOrPut(chapter) { content.chapters.getOrNull(chapter)?.let { TextPrep.segment(it) } ?: emptyList() }
    }

    fun start() {
        job = scope.launch {
            if (!openEngine()) { withContext(Dispatchers.Main) { onError("The voice engine couldn't start") }; return@launch }
            val firstSegs = segments(startPos.chapter)
            nextSeg = firstSegs.indexOfLast { it.paragraph < startPos.paragraph ||
                (it.paragraph == startPos.paragraph && it.start <= startPos.charOffset) }.coerceAtLeast(0)
            while (isActive) {
                if (chunks.size - playingIndex >= 3) { delay(1000); continue }
                val c = renderNext() ?: break
                withContext(Dispatchers.Main) { onReady(c) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        scope.cancel()
        runCatching { tts?.stop(); tts?.shutdown() }
        dir.deleteRecursively()
    }

    private suspend fun openEngine(): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val s = Prefs.current
        val (engine, voice) = book.voice?.takeIf { it.contains('|') }?.split('|', limit = 2)?.let { it[0] to it[1] }
            ?: (s.ttsEngine to s.ttsVoice)
        val listener = TextToSpeech.OnInitListener { ready.complete(it == TextToSpeech.SUCCESS) }
        val t = withContext(Dispatchers.Main) {
            if (engine.isBlank()) TextToSpeech(context, listener) else TextToSpeech(context, listener, engine)
        }
        tts = t
        if (withTimeoutOrNull(15_000) { ready.await() } != true) return false
        if (voice.isNotBlank()) runCatching { t.voices?.firstOrNull { it.name == voice }?.let { t.setVoice(it) } }
        t.setSpeechRate(if (book.speed > 0f) book.speed else s.speed)
        t.setPitch(s.pitch)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { utteranceId?.let { pending.remove(it)?.complete(true) } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { utteranceId?.let { pending.remove(it)?.complete(false) } }
            override fun onError(utteranceId: String?, errorCode: Int) { utteranceId?.let { pending.remove(it)?.complete(false) } }
        })
        return true
    }

    /** Renders the next stretch of text: short first so the speaker starts quickly, then ~3 minutes at a time. */
    private suspend fun renderNext(): Chunk? {
        val t = tts ?: return null
        val s = Prefs.current
        val maxChars = if (chunks.isEmpty()) 500 else minOf(3500, TextToSpeech.getMaxSpeechInputLength() - 200)
        while (nextChapter < content.chapters.size) {
            val segs = segments(nextChapter)
            if (nextSeg >= segs.size || segs.isEmpty()) { nextChapter++; nextSeg = 0; continue }
            val ch = content.chapters[nextChapter]
            val from = nextSeg
            val sb = StringBuilder()
            var i = from
            while (i < segs.size) {
                val seg = segs[i]
                val text = TextPrep.prepare(ch.paragraphs[seg.paragraph].substring(seg.start, seg.end), s).trim()
                if (sb.isNotEmpty() && sb.length + text.length > maxChars) break
                if (sb.isNotEmpty()) sb.append(if (i > from && segs[i - 1].paragraph != seg.paragraph) "\n\n" else " ")
                sb.append(text)
                i++
            }
            nextSeg = i
            if (sb.isBlank()) continue
            val index = chunks.size
            val file = File(dir, "c%05d.wav".format(index))
            val id = "chunk-$index"
            val done = CompletableDeferred<Boolean>()
            pending[id] = done
            val res = t.synthesizeToFile(sb.toString(), Bundle(), file, id)
            val ok = res == TextToSpeech.SUCCESS && (withTimeoutOrNull(10 * 60_000L) { done.await() } == true)
            if (!ok || !file.exists() || file.length() < 100) {
                withContext(Dispatchers.Main) { onError("The voice engine couldn't make audio for the speaker") }
                return null
            }
            val chunk = Chunk(index, nextChapter, from, i - 1, file, ch.title.ifBlank { "Chapter ${nextChapter + 1}" })
            synchronized(chunks) { chunks.add(chunk) }
            return chunk
        }
        return null
    }

    /** Estimates the book position from the playing chunk and how far into it the speaker is. */
    fun positionAt(chunkIndex: Int, fraction: Float): Position? {
        val c = synchronized(chunks) { chunks.getOrNull(chunkIndex) } ?: return null
        val segs = segments(c.chapter)
        val si = (c.fromSeg + ((c.toSeg - c.fromSeg + 1) * fraction.coerceIn(0f, 0.999f)).toInt()).coerceIn(c.fromSeg, c.toSeg)
        val seg = segs.getOrNull(si) ?: return Position(chapter = c.chapter)
        return Position(chapter = c.chapter, paragraph = seg.paragraph, charOffset = seg.start)
    }

    fun cursorAt(chunkIndex: Int, fraction: Float): TtsCursor? {
        val c = synchronized(chunks) { chunks.getOrNull(chunkIndex) } ?: return null
        val segs = segments(c.chapter)
        val si = (c.fromSeg + ((c.toSeg - c.fromSeg + 1) * fraction.coerceIn(0f, 0.999f)).toInt()).coerceIn(c.fromSeg, c.toSeg)
        val seg = segs.getOrNull(si) ?: return null
        return TtsCursor(c.chapter, seg.paragraph, seg.start, seg.end)
    }
}
