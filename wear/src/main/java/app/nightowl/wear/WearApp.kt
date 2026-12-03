package app.nightowl.wear

import android.app.Application
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.playback.PlaybackHub

class WearApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Library.init(this)
        Prefs.init(this)
        PlaybackHub.init(this)
    }
}
