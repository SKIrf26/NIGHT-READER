package app.nightowl.core.playback

import android.content.ComponentName
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Bookmark
import app.nightowl.core.model.Position
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar
import kotlin.math.sqrt

data class SleepState(
    val active: Boolean = false,
    val endOfChapter: Boolean = false,
    val remainingMs: Long = 0L,
    val totalMs: Long = 0L,
)

data class NowPlaying(
    val bookId: String? = null,
    val title: String = "",
    val author: String = "",
    val chapterTitle: String = "",
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val progress: Float = 0f,
    val speed: Float = 1f,
    val kind: BookKind = BookKind.EBOOK,
)

/**
 * A speaker outside the phone (Chromecast). The phone app supplies it; the hub routes
 * playback, positions and jumps through it while it is connected.
 */
interface RemoteRoute {
    val player: Player
    val name: String
    /** Start this book on the speaker at the given place. */
    fun play(book: Book, at: Position)
    /** Where the speaker is in the current book. */
    fun position(): Position?
    /** Jump within an ebook (read from here, bookmarks). */
    fun jump(at: Position)
    /** Fade-out support for the sleep timer (0..1). */
    fun setVolume(v: Float) {}
}

/**
 * Process-wide playback controller shared by the UI, the media service, the
 * sleep timer and the Wear OS bridge. Lives on the main thread.
 */
object PlaybackHub {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var exo: ExoPlayer? = null
    private var tts: TtsPlayer? = null
    private var loudness: LoudnessEnhancer? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null

    private val _player = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = _player
    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now
    private val _cursor = MutableStateFlow<TtsCursor?>(null)
    val cursor: StateFlow<TtsCursor?> = _cursor
    private val _caption = MutableStateFlow<CaptionLine?>(null)
    /** The sentence being read aloud right now, for the in-app captions. Null for audiobooks / when idle. */
    val caption: StateFlow<CaptionLine?> = _caption
    private val _sleep = MutableStateFlow(SleepState())
    val sleep: StateFlow<SleepState> = _sleep
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private var remote: RemoteRoute? = null
    private val _remoteName = MutableStateFlow<String?>(null)
    /** Name of the speaker being cast to, or null when playing on this device. */
    val remoteName: StateFlow<String?> = _remoteName

    /** Set by the media service so it can swap the session's player. */
    var onPlayerSwitched: ((Player) -> Unit)? = null

    private var book: Book? = null
    private var content: BookContent? = null
    /** Set while an ebook plays its own recorded narration (EPUB 3 Media Overlays). */
    private var narration: app.nightowl.core.model.SyncMap? = null
    private var narrationJob: Job? = null
    private val narrating get() = narration != null && _player.value === exo && book?.kind == BookKind.EBOOK
    private var chapterChars: LongArray = LongArray(0)
    private var pausedAt = 0L
    private var stoppedBySleepAt = 0L
    private var listenedPending = 0L
    private var tickJob: Job? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        Library.init(app)
        Prefs.init(app)
        startTicker()
        scope.launch { _cursor.collect { _caption.value = captionFor(it) } }
    }

    val currentBookId: String? get() = book?.id

    fun defaultPlayer(): Player = _player.value ?: exoPlayer()

    private fun exoPlayer(): ExoPlayer {
        exo?.let { return it }
        val s = Prefs.current
        val p = ExoPlayer.Builder(app)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(s.skipBackSec * 1000L)
            .setSeekForwardIncrementMs(s.skipForwardSec * 1000L)
            .setLooper(Looper.getMainLooper())
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(StreamingDataSource.factory(app)))
            .build()
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) onChapterEnded()
                saveProgress()
                publishNow()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) = onPlayingChanged(isPlaying)
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) markFinished()
                publishNow()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val streaming = p.currentMediaItem?.localConfiguration?.uri?.let { StreamingDataSource.isCloud(it) } == true
                _message.value = if (streaming) "Couldn't stream from Dropbox. Check your internet connection and try again."
                                 else "Couldn't play this file (${error.errorCodeName})"
                p.prepare() // ready to retry from the same spot
            }
        })
        exo = p
        applyAudioEffects()
        return p
    }

    private fun ttsPlayer(): TtsPlayer {
        tts?.let { return it }
        val t = TtsPlayer(app, Looper.getMainLooper())
        t.onCursor = { _cursor.value = it }
        t.onChapterEnded = { ch ->
            onChapterEnded()
            if (content != null && ch >= content!!.chapters.size - 1) markFinished()
            saveProgress()
        }
        t.onEngineError = { _message.value = it }
        t.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = onPlayingChanged(isPlaying)
            override fun onEvents(player: Player, events: Player.Events) = publishNow()
        })
        tts = t
        return t
    }

    private fun switchTo(p: Player) {
        if (_player.value === p) return
        _player.value?.pause()
        _player.value = p
        onPlayerSwitched?.invoke(p)
    }

    /** Binds to the media service so notifications / lock screen / watch controls appear. */
    fun ensureService() {
        if (controllerFuture != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(app, token).buildAsync()
    }

    fun clearMessage() { _message.value = null }

    /** Moves playback of the current (or last) book to a speaker. */
    fun attachRemote(route: RemoteRoute) {
        val b = book ?: Library.books.value.filter { it.kind != BookKind.COMIC }.maxByOrNull { it.lastOpenedAt }
        saveProgress()
        _player.value?.pause()
        remote = route
        _remoteName.value = route.name
        route.player.addListener(remoteListener)
        ensureService()
        switchTo(route.player)
        if (b != null) {
            book = Library.get(b.id)
            if (b.kind == BookKind.EBOOK) Library.loadContent(b.id)?.let { prepareContent(it) }
            route.play(Library.get(b.id) ?: b, Library.get(b.id)?.position ?: b.position)
        }
        publishNow()
    }

    /** Brings playback back to the phone, paused at the speaker's last position. */
    fun detachRemote() {
        val r = remote ?: return
        val pos = r.position()
        val id = book?.id
        if (pos != null && id != null) Library.update(id) { it.copy(position = pos) }
        r.player.removeListener(remoteListener)
        remote = null
        _remoteName.value = null
        _cursor.value = null
        book = null
        if (id != null) open(id, pos) else switchTo(exoPlayer())
    }

    private val remoteListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = onPlayingChanged(isPlaying)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && book?.kind == BookKind.AUDIO) onChapterEnded()
            publishNow()
        }
        override fun onPlaybackStateChanged(playbackState: Int) = publishNow()
    }

    /** Lets a speaker route report what is being read, so the reader can highlight it. */
    fun setRemoteCursor(c: TtsCursor?) { if (remote != null) _cursor.value = c }

    private fun stopNarration() {
        narrationJob?.cancel(); narrationJob = null
        narration = null
    }

    private fun startNarration(b: Book, map: app.nightowl.core.model.SyncMap, pos: Position) {
        val p = exoPlayer()
        val art = CoverProvider.uriFor(app, b)
        val items = b.tracks.mapIndexed { i, t ->
            MediaItem.Builder().setUri(t.uri).setMediaId("${b.id}#n$i")
                .setMediaMetadata(MediaMetadata.Builder().setTitle(b.title).setArtist(b.author)
                    .setAlbumTitle(b.title).setArtworkUri(art).build()).build()
        }
        val clip = map.atText(pos.chapter, pos.paragraph, pos.charOffset)
        narration = map
        p.setMediaItems(items, (clip?.track ?: 0).coerceIn(0, items.size - 1), clip?.beginMs ?: 0L)
        p.setPlaybackSpeed(if (b.speed > 0f) b.speed else Prefs.current.speed)
        p.skipSilenceEnabled = false
        p.prepare()
        switchTo(p)
        clip?.let { emitNarrationCursor(it) }
        narrationJob = scope.launch {
            var last: app.nightowl.core.model.SyncMap.Clip? = null
            while (isActive) {
                delay(120)
                val m = narration ?: break
                if (_player.value !== p) continue
                val c = m.atAudio(p.currentMediaItemIndex, p.currentPosition) ?: continue
                if (c != last) { last = c; emitNarrationCursor(c) }
            }
        }
    }

    private fun emitNarrationCursor(c: app.nightowl.core.model.SyncMap.Clip) {
        _cursor.value = TtsCursor(c.chapter, c.paragraph, c.start, c.end)
    }

    private fun narrationSeek(c: app.nightowl.core.model.SyncMap.Clip?) {
        val p = exo ?: return
        c ?: return
        p.seekTo(c.track, c.beginMs)
        emitNarrationCursor(c)
    }

    /** Switch an ebook with recorded narration between the narrator and a text-to-speech voice. */
    fun setNarrator(on: Boolean) {
        val b = book ?: return
        val pos = currentPosition()
        val wasPlaying = _player.value?.isPlaying == true
        saveProgress()
        Library.update(b.id) { it.copy(narrator = on) }
        _player.value?.pause()
        book = null
        open(b.id, pos, autoplay = wasPlaying)
    }

    val isNarrating: Boolean get() = narrating

    private fun prepareContent(c: BookContent) {
        content = c
        chapterChars = LongArray(c.chapters.size + 1).also { arr ->
            c.chapters.forEachIndexed { i, ch -> arr[i + 1] = arr[i] + ch.charCount }
        }
    }

    // ------------------------------------------------------------------ opening

    fun open(bookId: String, at: Position? = null, autoplay: Boolean = false) {
        val b = Library.get(bookId) ?: return
        if (book?.id == bookId && at == null) { if (autoplay) play(); return }
        saveProgress()
        _player.value?.pause()
        ensureService()
        remote?.let { route ->
            if (b.kind == BookKind.COMIC) return
            book = b
            Library.update(b.id) { it.copy(lastOpenedAt = System.currentTimeMillis()) }
            if (b.kind == BookKind.EBOOK) Library.loadContent(b.id)?.let { prepareContent(it) }
            route.play(b, at ?: b.position)
            publishNow()
            return
        }
        book = b
        Library.update(b.id) { it.copy(lastOpenedAt = System.currentTimeMillis()) }
        val pos = at ?: b.position
        stopNarration()
        if (b.kind == BookKind.EBOOK && b.hasNarration && b.narrator) {
            val c = Library.loadContent(b.id)
            val map = app.nightowl.core.model.SyncMap.load(java.io.File(Library.bookDir(b.id), "sync.json"))
            if (c != null && map != null && !map.isEmpty) {
                prepareContent(c)
                startNarration(b, map, pos)
                publishNow()
                if (autoplay) play()
                return
            }
        }
        when (b.kind) {
            BookKind.AUDIO -> {
                content = null
                val p = exoPlayer()
                val art = CoverProvider.uriFor(app, b)
                val items = b.tracks.mapIndexed { i, t ->
                    MediaItem.Builder()
                        .setUri(t.uri)
                        .setMediaId("${b.id}#$i")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(t.title)
                                .setArtist(b.author)
                                .setAlbumTitle(b.title)
                                .setTrackNumber(i + 1)
                                .setTotalTrackCount(b.tracks.size)
                                .setArtworkUri(art)
                                .build()
                        ).build()
                }
                p.setMediaItems(items, pos.chapter.coerceIn(0, (items.size - 1).coerceAtLeast(0)), pos.positionMs)
                p.setPlaybackSpeed(if (b.speed > 0f) b.speed else Prefs.current.speed)
                p.skipSilenceEnabled = Prefs.current.skipSilence
                p.prepare()
                switchTo(p)
            }
            BookKind.EBOOK -> {
                val c = Library.loadContent(b.id) ?: run { _message.value = "This book's text could not be loaded"; return }
                prepareContent(c)
                val t = ttsPlayer()
                val voice = b.voice
                if (voice != null && voice.contains('|')) {
                    val (eng, v) = voice.split('|', limit = 2)
                    t.ensureEngine(eng, v)
                } else t.refreshSettings()
                t.load(b, c, pos)
                switchTo(t)
            }
            BookKind.COMIC -> return
        }
        publishNow()
        if (autoplay) play()
    }

    // ------------------------------------------------------------------ transport

    fun play() {
        val p = _player.value ?: run {
            Library.books.value.filter { it.kind != BookKind.COMIC }.maxByOrNull { it.lastOpenedAt }?.let { open(it.id) }
            _player.value
        } ?: return
        ensureService()
        smartRewind()
        maybeStartBedtimeTimer()
        p.play()
    }

    fun pause() { _player.value?.pause() }

    fun toggle() { if (_player.value?.isPlaying == true || _player.value?.playWhenReady == true) pause() else play() }

    fun skipBack() {
        val p = _player.value ?: return
        if (narrating) {
            val cur = _cursor.value ?: return
            val m = narration ?: return
            val i = m.byText.indexOfFirst { it.chapter == cur.chapter && it.paragraph == cur.paragraph && it.start == cur.start }
            narrationSeek(m.byText.getOrNull((i - 1).coerceAtLeast(0))); return
        }
        if (p === tts) tts?.skipSentences(-2)
        else p.seekTo((p.currentPosition - Prefs.current.skipBackSec * 1000L).coerceAtLeast(0))
    }

    fun skipForward() {
        val p = _player.value ?: return
        if (narrating) {
            val cur = _cursor.value ?: return
            val m = narration ?: return
            val i = m.byText.indexOfFirst { it.chapter == cur.chapter && it.paragraph == cur.paragraph && it.start == cur.start }
            narrationSeek(m.byText.getOrNull(i + 1)); return
        }
        if (p === tts) tts?.skipSentences(2)
        else p.seekTo(p.currentPosition + Prefs.current.skipForwardSec * 1000L)
    }

    fun nextChapter() {
        if (narrating) { _cursor.value?.let { narrationSeek(narration?.firstFrom(it.chapter + 1, 0)) }; return }
        _player.value?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    }
    fun previousChapter() {
        val p = _player.value ?: return
        if (narrating) {
            val cur = _cursor.value ?: return
            val m = narration ?: return
            val startOfThis = m.firstFrom(cur.chapter, 0)
            val target = if (startOfThis != null && (startOfThis.paragraph < cur.paragraph || startOfThis.start < cur.start)) startOfThis
                         else m.firstFrom((cur.chapter - 1).coerceAtLeast(0), 0)
            narrationSeek(target); return
        }
        if (p.currentPosition > 4000 || !p.hasPreviousMediaItem()) p.seekTo(0) else p.seekToPreviousMediaItem()
    }

    fun seekChapter(index: Int) {
        if (narrating) { narrationSeek(narration?.firstFrom(index, 0)); return }
        _player.value?.seekTo(index, 0)
    }
    fun seekTo(ms: Long) { _player.value?.seekTo(ms) }

    fun readFrom(chapter: Int, paragraph: Int, autoplay: Boolean = true) {
        remote?.let { it.jump(Position(chapter, paragraph)); return }
        if (narrating) { narrationSeek(narration?.atText(chapter, paragraph, 0)); if (autoplay) play(); return }
        tts?.jumpTo(chapter, paragraph)
        if (autoplay) play()
    }

    fun skipParagraph(delta: Int) {
        if (narrating) {
            val cur = _cursor.value ?: return
            narrationSeek(if (delta > 0) narration?.firstFrom(cur.chapter, cur.paragraph + delta)
                          else narration?.atText(cur.chapter, (cur.paragraph + delta).coerceAtLeast(0), 0)); return
        }
        tts?.skipParagraphs(delta)
    }

    fun setSpeed(speed: Float) {
        val b = book ?: return
        _player.value?.setPlaybackSpeed(speed)
        Library.update(b.id) { it.copy(speed = speed) }
        book = Library.get(b.id)
        publishNow()
    }

    fun setVoiceForBook(key: String?) {
        val b = book ?: return
        Library.update(b.id) { it.copy(voice = key) }
        book = Library.get(b.id)
        if (key != null && key.contains('|')) {
            val (eng, v) = key.split('|', limit = 2)
            tts?.ensureEngine(eng, v)
        } else tts?.refreshSettings()
    }

    /** Re-apply global voice / pitch / audio options after settings changed. */
    fun settingsChanged() {
        if (book?.voice == null) tts?.refreshSettings()
        exo?.skipSilenceEnabled = Prefs.current.skipSilence
        applyAudioEffects()
    }

    private fun applyAudioEffects() {
        val p = exo ?: return
        val boost = Prefs.current.volumeBoost
        runCatching {
            if (boost <= 0) { loudness?.enabled = false; return }
            if (loudness == null && p.audioSessionId != C.AUDIO_SESSION_ID_UNSET) loudness = LoudnessEnhancer(p.audioSessionId)
            loudness?.setTargetGain(boost * 500)
            loudness?.enabled = true
        }
    }

    private fun smartRewind() {
        val p = _player.value ?: return
        val now = System.currentTimeMillis()
        val s = Prefs.current
        var rewindSec = 0
        if (stoppedBySleepAt > 0) {
            rewindSec = s.rewindAfterSleepSec
            stoppedBySleepAt = 0
        } else if (s.smartRewind && pausedAt > 0) {
            val gap = now - pausedAt
            rewindSec = when {
                gap > 60 * 60_000 -> 30
                gap > 10 * 60_000 -> 20
                gap > 60_000 -> 10
                else -> 0
            }
        }
        pausedAt = 0
        if (rewindSec <= 0) return
        if (p === tts) tts?.skipSentences(-(rewindSec / 4).coerceAtLeast(1))
        else p.seekTo((p.currentPosition - rewindSec * 1000L).coerceAtLeast(0))
    }

    // ------------------------------------------------------------------ progress

    private fun onPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) { pausedAt = System.currentTimeMillis(); saveProgress() }
        publishNow()
    }

    private fun currentPosition(): Position? {
        val b = book ?: return null
        remote?.let { return it.position() }
        val p = _player.value ?: return null
        return when (b.kind) {
            BookKind.AUDIO -> Position(chapter = p.currentMediaItemIndex, positionMs = p.currentPosition)
            BookKind.EBOOK -> if (narrating) _cursor.value?.let { Position(it.chapter, it.paragraph, it.start) }
                              else tts?.currentPosition()
            BookKind.COMIC -> null
        }
    }

    private fun progressOf(b: Book, pos: Position): Float = when (b.kind) {
        BookKind.AUDIO -> {
            val total = b.totalDurationMs
            if (total <= 0) 0f else {
                val before = b.tracks.take(pos.chapter).sumOf { it.durationMs }
                ((before + pos.positionMs).toFloat() / total).coerceIn(0f, 1f)
            }
        }
        BookKind.EBOOK -> {
            val total = chapterChars.lastOrNull() ?: 0L
            if (total <= 0) 0f else {
                val c = content
                var inChapter = 0L
                if (c != null && pos.chapter in c.chapters.indices) {
                    val ps = c.chapters[pos.chapter].paragraphs
                    for (i in 0 until pos.paragraph.coerceAtMost(ps.size)) inChapter += ps[i].length + 1
                    inChapter += pos.charOffset
                }
                ((chapterChars.getOrElse(pos.chapter) { 0L } + inChapter).toFloat() / total).coerceIn(0f, 1f)
            }
        }
        BookKind.COMIC -> b.progress
    }

    fun saveProgress() {
        val b = book ?: return
        val pos = currentPosition() ?: return
        val listened = listenedPending
        listenedPending = 0
        Library.update(b.id) { it.copy(position = pos, progress = progressOf(it, pos), listenedMs = it.listenedMs + listened) }
    }

    private fun markFinished() {
        val b = book ?: return
        Library.update(b.id) { it.copy(finished = true, progress = 1f) }
    }

    private fun publishNow() {
        val b = book
        val p = _player.value
        if (b == null || p == null) { _now.value = NowPlaying(); return }
        val narr = narrating
        val cur = _cursor.value
        val idx = if (narr && cur != null) cur.chapter else p.currentMediaItemIndex
        val chTitle = if (narr) content?.chapters?.getOrNull(cur?.chapter ?: 0)?.title ?: ""
                      else p.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
        val pos = currentPosition()
        _now.value = NowPlaying(
            bookId = b.id, title = b.title, author = b.author, chapterTitle = chTitle,
            chapterIndex = idx, chapterCount = if (narr) content?.chapters?.size ?: 0 else p.mediaItemCount,
            isPlaying = p.isPlaying || (p === tts && tts?.isActuallyPlaying == true),
            positionMs = p.currentPosition.coerceAtLeast(0),
            durationMs = p.duration.let { if (it == C.TIME_UNSET) 0L else it },
            progress = if (pos != null) progressOf(b, pos) else b.progress,
            speed = p.playbackParameters.speed, kind = b.kind,
        )
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = scope.launch {
            var n = 0
            var last = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis()
                val dt = now - last
                last = now
                val playing = _player.value?.let { it.isPlaying || (it === tts && tts?.isActuallyPlaying == true) } == true
                if (playing) listenedPending += dt
                tickSleep(dt, playing)
                if (playing) publishNow()
                if (++n % 10 == 0 && playing) saveProgress()
            }
        }
    }

    // ------------------------------------------------------------------ bookmarks

    fun addBookmark(label: String? = null, note: String = "", highlight: Int = 0, at: Position? = null): Bookmark? {
        val b = book ?: return null
        val pos = at ?: currentPosition() ?: return null
        val chTitle = when (b.kind) {
            BookKind.AUDIO -> b.tracks.getOrNull(pos.chapter)?.title
            else -> content?.chapters?.getOrNull(pos.chapter)?.title
        } ?: "Chapter ${pos.chapter + 1}"
        val bm = Bookmark(System.currentTimeMillis(), pos, label ?: chTitle, note, highlightColor = highlight)
        Library.update(b.id) { it.copy(bookmarks = it.bookmarks + bm) }
        return bm
    }

    fun jumpToBookmark(bm: Bookmark) {
        val b = book ?: return
        when (b.kind) {
            BookKind.AUDIO -> _player.value?.seekTo(bm.position.chapter, bm.position.positionMs)
            BookKind.EBOOK -> when {
                remote != null -> remote?.jump(bm.position)
                narrating -> narrationSeek(narration?.atText(bm.position.chapter, bm.position.paragraph, bm.position.charOffset))
                else -> tts?.jumpTo(bm.position.chapter, bm.position.paragraph, bm.position.charOffset)
            }
            BookKind.COMIC -> {}
        }
        publishNow()
    }

    // ------------------------------------------------------------------ sleep timer

    private var sensorManager: SensorManager? = null
    private var lastShake = 0L
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
            val now = System.currentTimeMillis()
            if (g > 2.3f && now - lastShake > 1500) {
                lastShake = now
                scope.launch { extendSleep() }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun startSleepTimer(minutes: Int) {
        val ms = minutes * 60_000L
        _sleep.value = SleepState(active = true, remainingMs = ms, totalMs = ms)
        restoreVolume()
        registerShake()
    }

    fun startSleepEndOfChapter() {
        _sleep.value = SleepState(active = true, endOfChapter = true)
        restoreVolume()
        registerShake()
    }

    fun extendSleep(minutes: Int? = null) {
        val s = _sleep.value
        if (!s.active || s.endOfChapter) return
        val add = (minutes ?: Prefs.current.sleepDefaultMin) * 60_000L
        val newRemaining = if (minutes == null) s.totalMs.coerceAtLeast(add) else s.remainingMs + add
        _sleep.value = s.copy(remainingMs = newRemaining, totalMs = maxOf(s.totalMs, newRemaining))
        restoreVolume()
        vibrate()
    }

    fun cancelSleepTimer() {
        _sleep.value = SleepState()
        restoreVolume()
        unregisterShake()
    }

    private fun tickSleep(dt: Long, playing: Boolean) {
        val s = _sleep.value
        if (!s.active || s.endOfChapter || !playing) return
        val remaining = s.remainingMs - dt
        if (remaining <= 0) {
            sleepNow()
            return
        }
        _sleep.value = s.copy(remainingMs = remaining)
        val fadeMs = Prefs.current.sleepFadeSec * 1000L
        if (fadeMs > 0 && remaining < fadeMs) setVolume(remaining.toFloat() / fadeMs) else restoreVolume()
    }

    private fun onChapterEnded() {
        val s = _sleep.value
        if (s.active && s.endOfChapter) sleepNow()
    }

    private fun sleepNow() {
        pause()
        stoppedBySleepAt = System.currentTimeMillis()
        addBookmark(label = "Fell asleep here")
        cancelSleepTimer()
    }

    private fun maybeStartBedtimeTimer() {
        val s = Prefs.current
        if (!s.bedtimeAuto || _sleep.value.active) return
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val inWindow = if (s.bedtimeStartHour <= s.bedtimeEndHour) h in s.bedtimeStartHour until s.bedtimeEndHour
                       else h >= s.bedtimeStartHour || h < s.bedtimeEndHour
        if (inWindow) startSleepTimer(s.sleepDefaultMin)
    }

    private fun setVolume(v: Float) {
        exo?.volume = v
        tts?.ttsVolume = v
        remote?.setVolume(v)
    }

    private fun restoreVolume() = setVolume(1f)

    private fun registerShake() {
        if (!Prefs.current.shakeToExtend) return
        val sm = sensorManager ?: (app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).also { sensorManager = it }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.unregisterListener(shakeListener)
            sm.registerListener(shakeListener, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun unregisterShake() { sensorManager?.unregisterListener(shakeListener) }

    private fun vibrate() {
        runCatching {
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") (app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            v.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun captionFor(c: TtsCursor?): CaptionLine? {
        if (c == null || book?.kind != BookKind.EBOOK) return null
        val para = content?.chapters?.getOrNull(c.chapter)?.paragraphs?.getOrNull(c.paragraph) ?: return null
        var a = c.start.coerceIn(0, para.length); var b = c.end.coerceIn(a, para.length)
        // "Smoother reading" sends several sentences at once; caption just the one with the current word.
        if (b - a > 180 && c.wordStart in a until b) {
            val bi = java.text.BreakIterator.getSentenceInstance()
            bi.setText(para)
            val s0 = bi.preceding(c.wordStart + 1).takeIf { x -> x != java.text.BreakIterator.DONE } ?: a
            val e0 = bi.following(c.wordStart).takeIf { x -> x != java.text.BreakIterator.DONE } ?: b
            a = maxOf(a, s0); b = minOf(b, e0)
        }
        val raw = para.substring(a, b)
        val lead = raw.length - raw.trimStart().length
        val text = raw.trim()
        if (text.isEmpty()) return null
        val ws = if (c.wordStart >= 0) c.wordStart - a - lead else -1
        val we = if (c.wordEnd >= 0) c.wordEnd - a - lead else -1
        return CaptionLine(text, if (ws in 0 until text.length) ws else -1, if (we in 1..text.length && ws >= 0) we else -1)
    }
}

/** One caption: the sentence being read and, when the voice reports it, the word being spoken (indices into [text]). */
data class CaptionLine(val text: String, val wordStart: Int = -1, val wordEnd: Int = -1)
