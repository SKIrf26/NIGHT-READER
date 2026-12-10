package app.nightowl.cast

import android.content.Context
import app.nightowl.dropbox.DropboxSync
import app.nightowl.dropbox.DropboxClient
import app.nightowl.core.playback.StreamingDataSource
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.mediarouter.app.MediaRouteButton
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Position
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.playback.RemoteRoute
import app.nightowl.ui.UiEvents
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Plays the current book on Chromecast / Google Cast speakers and speaker groups. */
object CastRoute : RemoteRoute, SessionAvailabilityListener {
    private lateinit var app: Context
    private var castContext: CastContext? = null
    private var cast: CastPlayer? = null
    private var server: LocalMediaServer? = null
    private var renderer: TtsRenderer? = null
    private var currentBook: Book? = null
    private val main = Handler(Looper.getMainLooper())
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available

    /** Call from the activity. Does nothing on phones without Google Play services. */
    fun init(context: Context) {
        if (cast != null) return
        app = context.applicationContext
        try {
            val cc = CastContext.getSharedInstance(app)
            castContext = cc
            cast = CastPlayer(cc).also { it.setSessionAvailabilityListener(this) }
            server = LocalMediaServer(app)
            _available.value = true
        } catch (e: Exception) {
            _available.value = false
        }
    }

    override val player: Player get() = cast!!
    override val name: String
        get() = castContext?.sessionManager?.currentCastSession?.castDevice?.friendlyName ?: "speaker"

    override fun onCastSessionAvailable() {
        if (server?.start() != true) { say("Couldn't start streaming to the speaker"); return }
        if (server?.lanAddress() == null) { say("Connect your phone to Wi-Fi to play on a speaker"); return }
        PlaybackHub.attachRemote(this)
        main.post(ticker)
    }

    override fun onCastSessionUnavailable() {
        main.removeCallbacks(ticker)
        PlaybackHub.detachRemote()
        renderer?.stop(); renderer = null
        server?.stop()
        currentBook = null
    }

    override fun play(book: Book, at: Position) {
        val p = cast ?: return
        val srv = server ?: return
        renderer?.stop(); renderer = null
        srv.clear()
        currentBook = book
        val art = book.coverPath?.let { path -> File(path).takeIf { it.exists() }?.let { srv.serveFile("c/${book.id}.jpg", it, "image/jpeg") } }
        val speed = if (book.speed > 0f) book.speed else Prefs.current.speed
        when (book.kind) {
            BookKind.AUDIO -> {
                val items = book.tracks.mapIndexed { i, t ->
                    val uri = Uri.parse(t.uri)
                    val mime = mimeFor(uri)
                    val url = if (StreamingDataSource.isCloud(uri)) {
                        val id = DropboxSync.idOf(t.uri)
                        srv.serveRemote("a/${book.id}/$i", mime) { DropboxClient.tempLinkBlocking(id) }
                    } else srv.serveUri("a/${book.id}/$i", uri, mime)
                    item(url, mime, book, t.title, art, i, book.tracks.size)
                }
                if (items.isEmpty()) return
                p.setMediaItems(items, at.chapter.coerceIn(0, items.size - 1), at.positionMs)
                p.setPlaybackSpeed(speed)
                p.prepare()
                p.play()
                say("Playing on $name")
            }
            BookKind.EBOOK -> {
                val content = Library.loadContent(book.id) ?: run { say("This book's text couldn't be loaded"); return }
                p.clearMediaItems()
                say("Preparing the voice for $name…")
                val r = TtsRenderer(app, book, content, at,
                    onReady = ready@{ chunk ->
                        if (renderer == null || currentBook?.id != book.id) return@ready
                        val url = srv.serveFile("t/${book.id}/${chunk.index}.wav", chunk.file, "audio/wav")
                        val mi = item(url, "audio/wav", book, chunk.title, art, chunk.index, 0)
                        if (chunk.index == 0) {
                            p.setMediaItems(listOf(mi))
                            p.prepare()
                            p.play()
                            say("Reading on $name")
                        } else {
                            p.addMediaItem(mi)
                            // The speaker caught up with the voice: carry on with the new piece
                            if (p.playbackState == Player.STATE_ENDED) { p.seekTo(chunk.index, 0); p.play() }
                        }
                    },
                    onError = { say(it) },
                )
                renderer = r
                r.start()
            }
            BookKind.COMIC -> {}
        }
    }

    override fun position(): Position? {
        val p = cast ?: return null
        val b = currentBook ?: return null
        return when (b.kind) {
            BookKind.AUDIO -> Position(chapter = p.currentMediaItemIndex, positionMs = p.currentPosition.coerceAtLeast(0))
            BookKind.EBOOK -> renderer?.positionAt(p.currentMediaItemIndex, fraction(p)) ?: b.position
            BookKind.COMIC -> null
        }
    }

    override fun jump(at: Position) {
        val b = currentBook ?: return
        if (b.kind == BookKind.AUDIO) cast?.seekTo(at.chapter, at.positionMs) else play(b, at)
    }

    override fun setVolume(v: Float) {
        val p = cast ?: return
        if (p.isCommandAvailable(Player.COMMAND_SET_VOLUME)) runCatching { p.volume = v }
    }

    private fun fraction(p: Player): Float {
        val d = p.duration
        return if (d == C.TIME_UNSET || d <= 0) 0f else p.currentPosition.toFloat() / d
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = cast
            val r = renderer
            if (p != null && r != null) {
                r.playingIndex = p.currentMediaItemIndex
                PlaybackHub.setRemoteCursor(r.cursorAt(p.currentMediaItemIndex, fraction(p)))
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun item(url: String, mime: String, book: Book, title: String, art: String?, index: Int, total: Int): MediaItem {
        val md = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(book.author)
            .setAlbumTitle(book.title)
            .setTrackNumber(index + 1)
            .apply { if (total > 0) setTotalTrackCount(total) }
            .setArtworkUri(art?.let { Uri.parse(it) })
            .build()
        return MediaItem.Builder().setUri(url).setMimeType(mime).setMediaId("${book.id}#$index").setMediaMetadata(md).build()
    }

    private fun mimeFor(uri: Uri): String {
        if (!StreamingDataSource.isCloud(uri))
            runCatching { app.contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("audio/") }?.let { return it }
        val name = uri.fragment ?: uri.lastPathSegment
        return when (name?.substringAfterLast('.', "")?.lowercase()) {
            "m4a", "m4b", "aac", "mp4" -> "audio/mp4"
            "ogg", "oga", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "webm" -> "audio/webm"
            else -> "audio/mpeg"
        }
    }

    private fun say(msg: String) { UiEvents.snackbar.tryEmit(msg) }
}

/** The standard Cast icon. Hidden until a Cast speaker is found on your Wi-Fi. */
@Composable
fun CastButton() {
    val available by CastRoute.available.collectAsStateWithLifecycle()
    if (!available) return
    AndroidView(
        factory = { ctx -> MediaRouteButton(ctx).also { CastButtonFactory.setUpMediaRouteButton(ctx.applicationContext, it) } },
        modifier = Modifier.size(48.dp),
    )
}
