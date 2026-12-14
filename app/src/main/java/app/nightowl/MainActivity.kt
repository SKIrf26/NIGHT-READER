package app.nightowl

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.nightowl.importer.Importer
import app.nightowl.ui.AppRoot
import app.nightowl.ui.UiEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lets the reader react to the volume keys (optional page turning). */
object KeyBus {
    var handler: ((Int) -> Boolean)? = null
}

class MainActivity : AppCompatActivity() {

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        app.nightowl.cast.CastRoute.init(this)
        setContent { AppRoot() }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra("open_player", false)) { UiEvents.openNowPlaying.tryEmit(Unit); return }
        intent.data?.takeIf { it.scheme == "nightreader-dropbox" }?.let { data ->
            setIntent(Intent(this, MainActivity::class.java))
            val code = data.getQueryParameter("code")
            val err = data.getQueryParameter("error_description") ?: data.getQueryParameter("error")
            lifecycleScope.launch {
                if (code == null) { UiEvents.snackbar.tryEmit("Dropbox: ${err ?: "sign-in was cancelled"}"); return@launch }
                runCatching { app.nightowl.dropbox.DropboxClient.finishLogin(code) }
                    .onSuccess { UiEvents.snackbar.tryEmit("Dropbox connected"); UiEvents.openRoute.tryEmit("dropbox") }
                    .onFailure { UiEvents.snackbar.tryEmit(it.message ?: "Dropbox sign-in failed") }
            }
            return
        }
        val uris = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { uris.add(it) }
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.addAll(it) }
        }
        if (uris.isEmpty()) return
        setIntent(Intent(this, MainActivity::class.java))
        lifecycleScope.launch {
            UiEvents.importing.value = true
            val r = withContext(Dispatchers.IO) { Importer.importUris(this@MainActivity, uris) }
            UiEvents.importing.value = false
            UiEvents.report(r)
            r.added.singleOrNull()?.let { UiEvents.openBook.tryEmit(it.id) }
        }
    }

    override fun onStart() {
        super.onStart()
        app.nightowl.dropbox.DropboxSync.syncSoon()
        app.nightowl.sync.KoSync.pullRecentSoon()
        app.nightowl.importer.AutoImport.runIfEnabled()
    }

    override fun onStop() {
        super.onStop()
        app.nightowl.dropbox.DropboxSync.syncSoon()
        app.nightowl.sync.KoSync.pushSoon()
    }

    /** Backed out of the app (not just switched away or screen off): stop reading unless asked not to. */
    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations && !app.nightowl.core.data.Prefs.current.keepPlayingAfterClose
            && app.nightowl.core.playback.PlaybackHub.remoteName.value == null) {
            app.nightowl.core.playback.PlaybackHub.pause()
            app.nightowl.core.playback.PlaybackHub.saveProgress()
        }
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) && KeyBus.handler?.invoke(keyCode) == true) return true
        return super.onKeyDown(keyCode, event)
    }
}
