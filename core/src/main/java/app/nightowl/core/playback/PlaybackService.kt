package app.nightowl.core.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Hosts the MediaSession. This is what gives the app its notification, lock-screen
 * controls, Bluetooth / headset buttons and the automatic Wear OS "phone media" controls.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        PlaybackHub.init(this)
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_player", true)
        }
        val builder = MediaSession.Builder(this, PlaybackHub.defaultPlayer())
        if (launch != null) {
            builder.setSessionActivity(
                PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
        session = builder.build()
        PlaybackHub.onPlayerSwitched = { p -> session?.player = p }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiped away from recent apps: stop reading unless the user asked to keep playing. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (!app.nightowl.core.data.Prefs.current.keepPlayingAfterClose && p != null && p.playWhenReady) {
            PlaybackHub.pause()
            PlaybackHub.saveProgress()
        }
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        PlaybackHub.saveProgress()
        PlaybackHub.onPlayerSwitched = null
        session?.release()
        session = null
        super.onDestroy()
    }
}
