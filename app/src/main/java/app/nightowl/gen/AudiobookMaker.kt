package app.nightowl.gen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.SyncMap
import app.nightowl.core.model.Track
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.playback.TextPrep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Records an ebook as an audiobook with the chosen voice: one .m4a per chapter plus a sentence-level
 * sync map, so the result plays like a narrated book (highlighting, captions, watch, speakers).
 * Finished chapters are kept, so an interrupted run picks up where it stopped.
 */
object AudiobookMaker {
    data class State(val bookId: String, val title: String, val fraction: Float, val chapter: Int, val chapters: Int,
                     val startedAt: Long, val doneChars: Long = 0, val error: String? = null,
                     /** null = making an audiobook; else the paired audiobook being synced for read-along */
                     val alignWith: String? = null) {
        val what get() = if (alignWith != null) "Setting up read-along" else "Making audiobook"
        /** Rough time left, once there's enough to go on. */
        val etaMs: Long? get() {
            val el = System.currentTimeMillis() - startedAt
            return if (fraction < 0.02f || el < 30_000) null else (el / fraction * (1 - fraction)).toLong()
        }
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    private const val GEN = "narration-gen"
    private const val CHARS_PER_SEC = 15.0 // ordinary narration pace

    fun isGenerated(b: Book) = File(Library.bookDir(b.id), "gen.json").exists()
    /** A real narrator came with the book (EPUB Media Overlays); nothing to make. */
    fun hasRealNarration(b: Book) = b.hasNarration && !isGenerated(b)
    fun voiceUsed(b: Book): String? = runCatching { JSONObject(File(Library.bookDir(b.id), "gen.json").readText()).optString("voice") }.getOrNull()

    fun estimateMs(b: Book) = (b.totalChars / CHARS_PER_SEC * 1000).toLong()
    fun estimateBytes(b: Book) = estimateMs(b) / 1000 * 6_000 // 48 kbit/s

    fun start(context: Context, bookId: String, alignWith: String? = null) {
        if (_state.value?.let { it.error == null } == true) return
        val b = Library.get(bookId) ?: return
        _state.value = State(bookId, b.title, 0f, 0, b.chapterTitles.size, System.currentTimeMillis(), alignWith = alignWith)
        try {
            ContextCompat.startForegroundService(context, Intent(context, AudiobookService::class.java).putExtra("id", bookId))
        } catch (e: Exception) {
            runInApp(context.applicationContext, bookId)
        }
    }

    fun cancel(context: Context) {
        inApp?.let { it.cancel(); inApp = null; _state.value = null
            app.nightowl.ui.UiEvents.snackbar.tryEmit("Stopped. Chapters already made are kept; start again to continue."); return }
        runCatching { context.startService(Intent(context, AudiobookService::class.java).setAction(AudiobookService.ACTION_CANCEL)) }
    }

    private var inApp: kotlinx.coroutines.Job? = null

    /** Used when the phone won't allow background recording: records while Night Reader stays open. */
    internal fun runInApp(context: Context, bookId: String) {
        val ui = app.nightowl.ui.UiEvents
        ui.snackbar.tryEmit("Your phone won't let this run in the background, so keep Night Reader open (screen can dim) while it records.")
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val wake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "NightReader:makeInApp").apply {
            setReferenceCounted(false); acquire(6 * 60 * 60_000L)
        }
        inApp = ui.background.launch(Dispatchers.Default) {
            try {
                run(context, bookId)
                ui.snackbar.tryEmit(if (_state.value?.alignWith != null) "Read-along is ready: press play in “${_state.value?.title}”"
                    else "“${_state.value?.title ?: "Your book"}” is ready as an audiobook")
                _state.value = null
            } catch (c: kotlinx.coroutines.CancellationException) {
                _state.value = null
            } catch (t: Throwable) {
                val msg = t.message ?: "Something went wrong"
                _state.value = _state.value?.copy(error = msg)
                ui.snackbar.tryEmit("Couldn't finish the audiobook: $msg. Start again to continue.")
            } finally {
                runCatching { wake.release() }
                inApp = null
            }
        }
    }

    fun clearError() { if (_state.value?.error != null) _state.value = null }
    internal fun internalSet(v: State?) { _state.value = v }

    /** Deletes the recorded audio; the book goes back to being read by a voice. */
    fun remove(b: Book) {
        val dir = Library.bookDir(b.id)
        File(dir, GEN).deleteRecursively()
        if (isGenerated(b)) {
            File(dir, "gen.json").delete(); File(dir, "sync.json").delete()
            Library.update(b.id, keepTimestamp = true) { it.copy(tracks = emptyList()) }
            if (PlaybackHub.currentBookId == b.id && !PlaybackHub.now.value.isPlaying) PlaybackHub.setNarrator(false)
        }
    }

    // ------------------------------------------------------------------ the work (runs in AudiobookService)

    internal suspend fun run(context: Context, bookId: String) {
        _state.value?.alignWith?.let { audioId ->
            val e = Library.get(bookId) ?: throw IOException("Book not found")
            val a = Library.get(audioId) ?: throw IOException("The paired audiobook isn't in the library any more")
            app.nightowl.pair.ReadAlong.align(context, e, a) { f -> _state.value = _state.value?.copy(fraction = f) }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (PlaybackHub.currentBookId == bookId && !PlaybackHub.now.value.isPlaying) PlaybackHub.setNarrator(true)
            }
            return
        }
        val b = Library.get(bookId) ?: throw IOException("Book not found")
        val content = Library.loadContent(b.id) ?: throw IOException("This book's text could not be loaded")
        val dir = File(Library.bookDir(b.id), GEN).apply { mkdirs() }
        val s = Prefs.current
        val (engine, voice) = b.voice?.takeIf { it.contains('|') }?.split('|', limit = 2)?.let { it[0] to it[1] }
            ?: (s.ttsEngine to s.ttsVoice)
        // a different voice than last time? start again
        val stamp = File(dir, "voice.txt")
        if (stamp.exists() && stamp.readText() != "$engine|$voice") dir.listFiles()?.forEach { it.delete() }
        stamp.writeText("$engine|$voice")

        val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
        suspend fun openEngine(): TextToSpeech {
            val ready = CompletableDeferred<Boolean>()
            val listener = TextToSpeech.OnInitListener { ready.complete(it == TextToSpeech.SUCCESS) }
            val t = withContext(Dispatchers.Main) {
                if (engine.isBlank()) TextToSpeech(context, listener) else TextToSpeech(context, listener, engine)
            }
            if (withTimeoutOrNull(30_000) { ready.await() } != true) {
                runCatching { t.shutdown() }; throw IOException("The voice app didn't start. Open it once, or pick another voice.")
            }
            if (voice.isNotBlank()) runCatching { t.voices?.firstOrNull { it.name == voice }?.let { t.setVoice(it) } }
            t.setSpeechRate(1.0f) // pace is set when listening, with the speed control
            t.setPitch(s.pitch)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { id?.let { pending.remove(it)?.complete(true) } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { id?.let { pending.remove(it)?.complete(false) } }
                override fun onError(id: String?, code: Int) { id?.let { pending.remove(it)?.complete(false) } }
            })
            return t
        }
        var tts = openEngine()
        var restarts = 0
        try {
            val locale = runCatching { tts.voice?.locale }.getOrNull() ?: Locale.getDefault()
            val total = content.chapters.sumOf { ch -> ch.paragraphs.sumOf { it.length + 1L } }.coerceAtLeast(1)
            var doneChars = 0L
            val tmp = File(dir, "say.wav")

            for ((ci, ch) in content.chapters.withIndex()) {
                coroutineContext.ensureActive()
                val chChars = ch.paragraphs.sumOf { it.length + 1L }
                val out = File(dir, "ch%03d.m4a".format(ci))
                val map = File(dir, "ch%03d.json".format(ci))
                if (out.exists() && map.exists()) { doneChars += chChars; continue }
                val segs = TextPrep.segment(ch, locale, 0)
                if (segs.isEmpty()) { map.writeText("[]"); doneChars += chChars; continue }
                val part = File(dir, "ch%03d.part".format(ci))
                var writer: AacWriter? = null
                val clips = JSONArray()
                try {
                    for ((si, seg) in segs.withIndex()) {
                        coroutineContext.ensureActive()
                        val text = TextPrep.prepare(ch.paragraphs[seg.paragraph].substring(seg.start, seg.end), s).trim()
                        if (text.any { it.isLetterOrDigit() }) {
                            val id = "g$ci-$si"
                            // ask the voice for this sentence; if the voice app crashed or hung, restart it and try again
                            var ok = false
                            for (attempt in 0..1) {
                                val done = CompletableDeferred<Boolean>()
                                pending[id] = done
                                tmp.delete()
                                val res = runCatching { tts.synthesizeToFile(text, Bundle(), tmp, id) }.getOrDefault(TextToSpeech.ERROR)
                                ok = res == TextToSpeech.SUCCESS && withTimeoutOrNull(90_000) { done.await() } == true
                                if (ok || attempt == 1) break
                                pending.remove(id)
                                if (++restarts > 25) throw IOException("The voice keeps failing. Try a different voice.")
                                runCatching { tts.stop(); tts.shutdown() }
                                kotlinx.coroutines.delay(2_000)
                                tts = openEngine()
                            }
                            if (ok && tmp.length() > 44) {
                                val pcm = Wav.read(tmp)
                                val w = writer ?: AacWriter(part, pcm.rate).also { writer = it }
                                val voiceSamples = Wav.trim(pcm.samples, pcm.rate)
                                if (voiceSamples.isNotEmpty()) {
                                    val begin = w.ms
                                    w.write(if (pcm.rate == w.rate) voiceSamples else resample(voiceSamples, pcm.rate, w.rate))
                                    clips.put(JSONArray(listOf(begin, w.ms, seg.paragraph, seg.start, seg.end)))
                                }
                            }
                        }
                        // natural pauses: short after a sentence, longer between paragraphs and after headings
                        val next = segs.getOrNull(si + 1)
                        writer?.silence(when {
                            next == null -> 900
                            next.paragraph != seg.paragraph -> if (seg.paragraph == 0) 900 else 600
                            else -> 260
                        })
                        val fr = (doneChars + seg.end + ch.paragraphs.take(seg.paragraph).sumOf { it.length + 1L }).toFloat() / total
                        _state.value = _state.value?.copy(fraction = fr.coerceIn(0f, 1f), chapter = ci, chapters = content.chapters.size)
                    }
                    writer?.finish()
                    writer = null
                    if (part.exists() && clips.length() > 0) part.renameTo(out) else part.delete()
                    map.writeText(clips.toString())
                } catch (t: Throwable) {
                    writer?.abort(); part.delete(); throw t
                }
                doneChars += chChars
            }
            tmp.delete()
            finishUp(context, b, content.chapters.size, dir, "$engine|$voice")
        } finally {
            runCatching { tts.stop(); tts.shutdown() }
        }
    }

    private fun resample(s: ShortArray, from: Int, to: Int): ShortArray {
        val n = (s.size.toLong() * to / from).toInt()
        return ShortArray(n) { i -> val p = i.toDouble() * from / to; val a = p.toInt().coerceAtMost(s.size - 1)
            val b = (a + 1).coerceAtMost(s.size - 1); val t = p - a; (s[a] * (1 - t) + s[b] * t).toInt().toShort() }
    }

    private suspend fun finishUp(context: Context, b: Book, chapters: Int, dir: File, voiceKey: String) {
        val tracks = ArrayList<Track>()
        val clips = ArrayList<SyncMap.Clip>()
        for (ci in 0 until chapters) {
            val out = File(dir, "ch%03d.m4a".format(ci)).takeIf { it.exists() } ?: continue
            val a = runCatching { JSONArray(File(dir, "ch%03d.json".format(ci)).readText()) }.getOrNull() ?: continue
            if (a.length() == 0) continue
            val ti = tracks.size
            var end = 0L
            for (i in 0 until a.length()) {
                val r = a.getJSONArray(i)
                clips.add(SyncMap.Clip(ti, r.getLong(0), r.getLong(1), ci, r.getInt(2), r.getInt(3), r.getInt(4)))
                end = r.getLong(1)
            }
            tracks.add(Track(Uri.fromFile(out).toString(), b.chapterTitles.getOrNull(ci)?.ifBlank { null } ?: "Chapter ${ci + 1}", end + 900))
        }
        if (tracks.isEmpty()) throw IOException("The voice made no audio for this book")
        val bookDir = Library.bookDir(b.id)
        SyncMap(clips).save(File(bookDir, "sync.json"))
        File(bookDir, "gen.json").writeText(JSONObject().put("voice", voiceKey).put("at", System.currentTimeMillis()).toString())
        withContext(Dispatchers.Main) {
            val wasPlaying = PlaybackHub.currentBookId == b.id && PlaybackHub.now.value.isPlaying
            Library.update(b.id, keepTimestamp = true) { it.copy(tracks = tracks, narrator = true) }
            if (PlaybackHub.currentBookId == b.id && !wasPlaying) PlaybackHub.setNarrator(true)
        }
    }

    // ------------------------------------------------------------------ export

    /** Copies the chapter files into a folder the user picked, named so any player sorts them in order. */
    suspend fun export(context: Context, b: Book, tree: Uri): Int = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Can't open that folder")
        val safe = b.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60).ifBlank { "Audiobook" }
        val folder = root.findFile(safe) ?: root.createDirectory(safe) ?: throw IOException("Can't create a folder there")
        var n = 0
        b.tracks.forEachIndexed { i, t ->
            val src = Uri.parse(t.uri).path?.let { File(it) }?.takeIf { it.exists() } ?: return@forEachIndexed
            val name = "%02d - %s".format(i + 1, t.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60))
            folder.findFile("$name.m4a")?.delete()
            val f = folder.createFile("audio/mp4", name) ?: return@forEachIndexed
            context.contentResolver.openOutputStream(f.uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
            n++
        }
        n
    }
}
