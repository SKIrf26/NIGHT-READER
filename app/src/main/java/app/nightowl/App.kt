package app.nightowl

import android.app.Application
import app.nightowl.core.data.Library
import app.nightowl.core.data.Prefs
import app.nightowl.core.playback.PlaybackHub
import app.nightowl.wear.WearSync

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Library.init(this)
        Prefs.init(this)
        PlaybackHub.init(this)
        WearSync.init(this)
        app.nightowl.dropbox.DropboxSync.init(this)
        app.nightowl.sync.KoSync.init(this)
        app.nightowl.importer.AutoImport.init(this)
    }
}
