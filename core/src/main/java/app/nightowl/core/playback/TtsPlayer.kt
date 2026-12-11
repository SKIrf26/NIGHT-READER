package app.nightowl.core.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.Position
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

/** Where the voice currently is, used by the reader to highlight the spoken sentence/word. */
data class TtsCursor(
    val chapter: Int,
    val paragraph: Int,
    val start: Int,
    val end: Int,
    val wordStart: Int = -1,
    val wordEnd: Int = -1,
)

/**
 * A Media3 [Player] that reads an ebook aloud with Android's TextToSpeech.
 * Each chapter is exposed as a media item so notifications, Bluetooth buttons,
 * Wear OS media controls and the sleep timer all work exactly like an audiobook.
 */
class TtsPlayer(private val context: Context, looper: Looper) : SimpleBasePlayer(looper) {

    companion object {
        private const val MS_PER_CHAR = 62L
        private const val LOOKAHEAD = 3
    }

    private val handler = Handler(looper)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var currentEngine: String? = null

    var book: Book? = null; private set
    var content: BookContent? = null; private set
    var chapter = 0; private set
    private var segs: List<Segment> = emptyList()
    private var segIndex = 0
    private var wordStart = -1
    private var wordEnd = -1
    private var identity = BooleanArray(0)

    private var playWhenReady = false
    private var playbackState = Player.STATE_IDLE
    private var speed = 1f
    private var pitch = 1f
    private var generation = 0
    private var queuedUntil = -1
    private var items: List<MediaItemData> = emptyList()

    /** Applied to each utterance; used by the sleep timer to fade out. */
    var ttsVolume = 1f

    var onCursor: ((TtsCursor) -> Unit)? = null
    var onChapterEnded: ((Int) -> Unit)? = null
    var onEngineError: ((String) -> Unit)? = null

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var resumeOnFocusGain = false
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        handler.post {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> { resumeOnFocusGain = false; internalPause() }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { if (playWhenReady) resumeOnFocusGain = true; internalPause() }
                AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocusGain) { resumeOnFocusGain = false; internalPlay() }
            }
        }
    }
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener(focusListener, handler)
        .setWillPauseWhenDucked(true)
        .build()

    private var noisyRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) handler.post { internalPause() }
        }
    }

    init {
        val s = Prefs.current
        speed = s.speed
        pitch = s.pitch
        ensureEngine(s.ttsEngine, s.ttsVoice)
    }

    // ---------------------------------------------------------------- engine

    fun ensureEngine(engine: String, voiceName: String) {
        if (tts != null && currentEngine == engine) {
            applyVoice(voiceName)
            return
        }
        tts?.shutdown()
        ttsReady = false
        currentEngine = engine
        val listener = TextToSpeech.OnInitListener { status ->
            handler.post {
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.setAudioAttributes(attrs)
                    tts?.setOnUtteranceProgressListener(progress)
                    applyVoice(voiceName)
                    tts?.setSpeechRate(speed)
                    tts?.setPitch(pitch)
                    if (playWhenReady) speakFrom(segIndex)
                } else {
                    onEngineError?.invoke("Text-to-speech engine failed to start")
                }
            }
        }
        tts = if (engine.isBlank()) TextToSpeech(context, listener) else TextToSpeech(context, listener, engine)
    }

    private fun applyVoice(voiceName: String) {
        val t = tts ?: return
        if (!ttsReady) return
        if (voiceName.isNotBlank()) {
            val v: Voice? = runCatching { t.voices?.firstOrNull { it.name == voiceName } }.getOrNull()
            if (v != null) t.setVoice(v)
        }
        if (playWhenReady) speakFrom(segIndex)
    }

    fun refreshSettings() {
        val s = Prefs.current
        if (content != null) {
            val keep = currentPosition()
            loadChapter(chapter)
            segIndex = segmentFor(keep.paragraph, keep.charOffset)
        }
        ensureEngine(s.ttsEngine, s.ttsVoice)
        tts?.setPitch(s.pitch)
        pitch = s.pitch
        if (playWhenReady) speakFrom(segIndex)
    }

    // ---------------------------------------------------------------- loading

    fun load(book: Book, content: BookContent, pos: Position) {
        stopSpeaking()
        this.book = book
        this.content = content
        val bookSpeed = if (book.speed > 0f) book.speed else Prefs.current.speed
        speed = bookSpeed
        tts?.setSpeechRate(speed)
        buildItems()
        loadChapter(pos.chapter.coerceIn(0, (content.chapters.size - 1).coerceAtLeast(0)))
        segIndex = segmentFor(pos.paragraph, pos.charOffset)
        playbackState = if (content.chapters.isEmpty()) Player.STATE_ENDED else Player.STATE_READY
        invalidateState()
        emitCursor()
    }

    private fun buildItems() {
        val b = book ?: return
        val c = content ?: return
        val art = CoverProvider.uriFor(context, b)
        items = c.chapters.mapIndexed { i, ch ->
            val md = MediaMetadata.Builder()
                .setTitle(ch.title.ifBlank { "Chapter ${i + 1}" })
                .setArtist(b.author)
                .setAlbumTitle(b.title)
                .setAlbumArtist(b.author)
                .setTrackNumber(i + 1)
                .setTotalTrackCount(c.chapters.size)
                .setArtworkUri(art)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build()
            val item = MediaItem.Builder().setMediaId("${b.id}#$i").setMediaMetadata(md).build()
            MediaItemData.Builder("${b.id}#$i")
                .setMediaItem(item)
                .setDurationUs(((ch.charCount * MS_PER_CHAR) / speed).toLong() * 1000L)
                .setIsSeekable(true)
                .build()
        }
    }

    private fun loadChapter(index: Int) {
        val c = content ?: return
        chapter = index
        segs = if (c.chapters.isEmpty()) emptyList()
               else TextPrep.segment(c.chapters[index], merge = if (Prefs.current.smoothSpeech) 280 else 0)
        identity = BooleanArray(segs.size)
        segIndex = 0
        wordStart = -1; wordEnd = -1
    }

    private fun segmentFor(paragraph: Int, charOffset: Int): Int {
        if (segs.isEmpty()) return 0
        val i = segs.indexOfLast { it.paragraph < paragraph || (it.paragraph == paragraph && it.start <= charOffset) }
        return i.coerceAtLeast(0)
    }

    // ---------------------------------------------------------------- public controls

    fun currentPosition(): Position {
        val s = segs.getOrNull(segIndex) ?: return Position(chapter = chapter)
        return Position(chapter = chapter, paragraph = s.paragraph, charOffset = s.start)
    }

    fun jumpTo(chapterIndex: Int, paragraph: Int, charOffset: Int = 0) {
        val c = content ?: return
        if (chapterIndex !in c.chapters.indices) return
        if (chapterIndex != chapter) loadChapter(chapterIndex)
        segIndex = segmentFor(paragraph, charOffset)
        if (playbackState == Player.STATE_ENDED) playbackState = Player.STATE_READY
        if (playWhenReady) speakFrom(segIndex) else emitCursor()
        invalidateState()
    }

    fun skipSentences(delta: Int) {
        if (segs.isEmpty()) return
        val target = segIndex + delta
        when {
            target < 0 && chapter > 0 -> { loadChapter(chapter - 1); segIndex = (segs.size - 1).coerceAtLeast(0) }
            target >= segs.size && chapter < (content?.chapters?.size ?: 0) - 1 -> { loadChapter(chapter + 1); segIndex = 0 }
            else -> segIndex = target.coerceIn(0, segs.size - 1)
        }
        if (playWhenReady) speakFrom(segIndex) else emitCursor()
        invalidateState()
    }

    fun skipParagraphs(delta: Int) {
        val cur = segs.getOrNull(segIndex)?.paragraph ?: 0
        val targetPara = cur + delta
        val i = segs.indexOfFirst { it.paragraph >= targetPara }
        if (delta > 0 && i < 0) { skipSentences(segs.size); return }
        segIndex = if (i < 0) 0 else i
        if (delta < 0 && targetPara < 0) segIndex = 0
        if (playWhenReady) speakFrom(segIndex) else emitCursor()
        invalidateState()
    }

    fun setBookSpeed(newSpeed: Float) {
        speed = newSpeed.coerceIn(0.3f, 4f)
        tts?.setSpeechRate(speed)
        buildItems()
        if (playWhenReady) speakFrom(segIndex)
        invalidateState()
    }

    val isActuallyPlaying: Boolean get() = playWhenReady && playbackState == Player.STATE_READY

    // ---------------------------------------------------------------- SimpleBasePlayer

    override fun getState(): State {
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
        ).build()
        val b = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed, pitch))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
        if (items.isEmpty()) {
            b.setPlaybackState(if (playbackState == Player.STATE_ENDED) Player.STATE_ENDED else Player.STATE_IDLE)
        } else {
            val pos = estimatedPositionMs()
            b.setPlaylist(items)
                .setCurrentMediaItemIndex(chapter.coerceIn(0, items.size - 1))
                .setContentPositionMs(pos)
                .setPlaybackState(playbackState)
        }
        return b.build()
    }

    private fun estimatedPositionMs(): Long {
        val s = segs.getOrNull(segIndex) ?: return 0L
        val extra = if (wordStart >= 0) wordStart else 0
        return ((s.charsBefore + extra) * MS_PER_CHAR / speed).toLong()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) internalPlay() else internalPause()
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (items.isNotEmpty() && playbackState == Player.STATE_IDLE) playbackState = Player.STATE_READY
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        internalPause()
        playbackState = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        stopSpeaking()
        abandonFocus()
        tts?.shutdown()
        tts = null
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        setBookSpeed(playbackParameters.speed)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_BACK -> skipSentences(-2)
            Player.COMMAND_SEEK_FORWARD -> skipSentences(2)
            else -> {
                val c = content
                if (c != null && mediaItemIndex in c.chapters.indices) {
                    if (mediaItemIndex != chapter) loadChapter(mediaItemIndex)
                    val ms = if (positionMs < 0) 0L else positionMs
                    val targetChar = (ms * speed / MS_PER_CHAR).toInt()
                    segIndex = segs.indexOfLast { it.charsBefore <= targetChar }.coerceAtLeast(0)
                    if (playbackState == Player.STATE_ENDED) playbackState = Player.STATE_READY
                    if (playWhenReady) speakFrom(segIndex) else emitCursor()
                }
            }
        }
        return Futures.immediateVoidFuture()
    }

    // ---------------------------------------------------------------- speaking

    private fun internalPlay() {
        if (content == null) return
        if (playbackState == Player.STATE_ENDED) {
            loadChapter(0); playbackState = Player.STATE_READY
        }
        if (playbackState == Player.STATE_IDLE) playbackState = Player.STATE_READY
        playWhenReady = true
        requestFocus()
        registerNoisy()
        if (ttsReady) speakFrom(segIndex)
        invalidateState()
    }

    private fun internalPause() {
        playWhenReady = false
        stopSpeaking()
        unregisterNoisy()
        invalidateState()
    }

    private fun stopSpeaking() {
        generation++
        queuedUntil = -1
        runCatching { tts?.stop() }
    }

    private fun speakFrom(index: Int) {
        val t = tts ?: return
        if (!ttsReady) return
        stopSpeaking()
        if (segs.isEmpty()) {
            // empty chapter: move on
            handler.post { finishChapter() }
            return
        }
        segIndex = index.coerceIn(0, segs.size - 1)
        queuedUntil = segIndex - 1
        t.setSpeechRate(speed)
        fillQueue()
        emitCursor()
    }

    private fun fillQueue() {
        val t = tts ?: return
        val c = content ?: return
        val s = Prefs.current
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, ttsVolume) }
        while (queuedUntil < segIndex + LOOKAHEAD && queuedUntil < segs.size - 1) {
            queuedUntil++
            val seg = segs[queuedUntil]
            val raw = c.chapters[chapter].paragraphs[seg.paragraph].substring(seg.start, seg.end)
            val text = TextPrep.prepare(raw, s)
            identity[queuedUntil] = text == raw
            val id = "$generation:$chapter:$queuedUntil"
            if (text.isBlank()) {
                t.playSilentUtterance(10, TextToSpeech.QUEUE_ADD, id)
            } else {
                t.speak(text, TextToSpeech.QUEUE_ADD, params, id)
            }
            val lastInPara = queuedUntil == segs.size - 1 || segs[queuedUntil + 1].paragraph != seg.paragraph
            // No added silence at all when the pause slider is at 0
            val pause = if (s.sentencePauseMs <= 0) 0 else s.sentencePauseMs + if (lastInPara) s.sentencePauseMs / 2 else 0
            if (pause > 0) t.playSilentUtterance(pause.toLong(), TextToSpeech.QUEUE_ADD, "$id:p")
        }
    }

    private fun parse(id: String?): Triple<Int, Int, Int>? {
        if (id == null || id.endsWith(":p")) return null
        val p = id.split(":")
        if (p.size != 3) return null
        val g = p[0].toIntOrNull() ?: return null
        if (g != generation) return null
        return Triple(g, p[1].toInt(), p[2].toInt())
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            handler.post {
                val (_, c, i) = parse(utteranceId) ?: return@post
                if (c != chapter) return@post
                segIndex = i
                wordStart = -1; wordEnd = -1
                emitCursor()
                invalidateState()
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            handler.post {
                val (_, c, i) = parse(utteranceId) ?: return@post
                if (c != chapter || i != segIndex || !identity.getOrElse(i) { false }) return@post
                wordStart = start; wordEnd = end
                emitCursor()
            }
        }

        override fun onDone(utteranceId: String?) {
            handler.post {
                val (_, c, i) = parse(utteranceId) ?: return@post
                if (c != chapter) return@post
                if (i >= segs.size - 1) finishChapter() else fillQueue()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = onDone(utteranceId)

        override fun onError(utteranceId: String?, errorCode: Int) = onDone(utteranceId)
    }

    private fun finishChapter() {
        val c = content ?: return
        val ended = chapter
        if (chapter < c.chapters.size - 1) {
            loadChapter(chapter + 1)
            onChapterEnded?.invoke(ended)
            if (playWhenReady) speakFrom(0)
        } else {
            playWhenReady = false
            playbackState = Player.STATE_ENDED
            stopSpeaking()
            onChapterEnded?.invoke(ended)
        }
        invalidateState()
    }

    private fun emitCursor() {
        val s = segs.getOrNull(segIndex) ?: return
        onCursor?.invoke(TtsCursor(chapter, s.paragraph, s.start, s.end,
            if (wordStart >= 0) s.start + wordStart else -1,
            if (wordEnd >= 0) s.start + wordEnd else -1))
    }

    private fun requestFocus() { audioManager.requestAudioFocus(focusRequest) }
    private fun abandonFocus() { audioManager.abandonAudioFocusRequest(focusRequest) }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(context, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        noisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        runCatching { context.unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }
}
