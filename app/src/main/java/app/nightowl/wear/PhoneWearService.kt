package app.nightowl.wear

import android.os.Handler
import android.os.Looper
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.core.wear.WearPaths
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Receives remote-control commands from the watch app. */
class PhoneWearService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WearPaths.CMD) return
        val cmd = String(event.data)
        Handler(Looper.getMainLooper()).post {
            PlaybackHub.init(applicationContext)
            WearSync.handleCommand(cmd)
        }
    }
}
