package app.nightowl.gen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.nightowl.MainActivity
import app.nightowl.R
import app.nightowl.ui.UiEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Keeps audiobook making going with the screen off, with a progress notification and a Cancel button. */
class AudiobookService : Service() {
    companion object {
        const val ACTION_CANCEL = "app.nightowl.gen.CANCEL"
        private const val CHANNEL = "make_audiobook"
        private const val ID = 4207
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Making audiobooks", NotificationManager.IMPORTANCE_LOW))
        if (intent?.action == ACTION_CANCEL) {
            job?.cancel()
            AudiobookMaker.state.value?.let { UiEvents.snackbar.tryEmit("Stopped. Chapters already made are kept; start again to continue.") }
            stopNow(); return START_NOT_STICKY
        }
        val id = intent?.getStringExtra("id")
        // Ask to keep running with the screen off. Some phones (seen on Android 16) refuse a type; try the others,
        // and if every one is refused, record inside the open app instead of crashing.
        if (!goForeground()) {
            stopNow()
            if (id != null) AudiobookMaker.runInApp(applicationContext, id)
            return START_NOT_STICKY
        }
        if (id == null) { stopNow(); return START_NOT_STICKY }
        if (job?.isActive == true) return START_NOT_STICKY

        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NightReader:make").apply {
            setReferenceCounted(false); acquire(12 * 60 * 60_000L)
        }
        val progress = scope.launch {
            AudiobookMaker.state.collectLatest { st ->
                if (st != null && st.error == null) {
                    val eta = st.etaMs?.let { " · about ${fmt(it)} left" } ?: ""
                    nm.notify(ID, note(if (st.alignWith != null) "${st.title}: listening to the audiobook$eta"
                        else "${st.title}: chapter ${st.chapter + 1} of ${st.chapters}$eta", st.fraction, st.what))
                }
            }
        }
        job = scope.launch {
            try {
                val align = AudiobookMaker.state.value?.alignWith != null
                AudiobookMaker.run(applicationContext, id)
                val t = AudiobookMaker.state.value?.title ?: "Your book"
                UiEvents.snackbar.tryEmit(if (align) "Read-along is ready: press play in “$t”" else "“$t” is ready as an audiobook")
                nm.notify(ID + 1, NotificationCompat.Builder(this@AudiobookService, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle(if (align) "Read-along ready" else "Audiobook ready")
                    .setContentText(if (align) "“$t” now plays the audiobook with the text highlighted"
                                    else "“$t” can now be played with its recorded voice").setAutoCancel(true)
                    .setContentIntent(openApp()).build())
                clearState()
            } catch (c: CancellationException) {
                clearState()
            } catch (t: Throwable) {
                val msg = t.message ?: "Something went wrong"
                setError(msg)
                UiEvents.snackbar.tryEmit("Couldn't finish: $msg. Start again to continue.")
            } finally {
                progress.cancel()
                stopNow()
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground(): Boolean {
        val note = note("Getting the voice ready…", 0f)
        val types = buildList {
            if (Build.VERSION.SDK_INT >= 35) add(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            if (Build.VERSION.SDK_INT >= 29) add(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            if (Build.VERSION.SDK_INT < 34) add(0)
        }
        for (t in types) {
            try { ServiceCompat.startForeground(this, ID, note, t); return true }
            catch (e: Exception) { android.util.Log.w("NightReader", "Foreground type $t refused: ${e.message}") }
        }
        return false
    }

    /** Android 15+: background work of this kind is limited to about 6 hours a day. Stop cleanly; finished chapters are kept. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        job?.cancel()
        AudiobookMaker.internalSet(AudiobookMaker.state.value?.copy(error = "Android pauses long background work after a few hours"))
        UiEvents.snackbar.tryEmit("Android paused audiobook making for now. Finished chapters are kept; start again to continue.")
        stopNow()
    }

    private fun clearState() { AudiobookMaker.internalSet(null) }
    private fun setError(m: String) { AudiobookMaker.internalSet(AudiobookMaker.state.value?.copy(error = m)) }

    private fun stopNow() {
        runCatching { wake?.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); runCatching { wake?.release() }; super.onDestroy() }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun note(text: String, fraction: Float, what: String = "Making audiobook"): Notification {
        val cancel = PendingIntent.getService(this, 1, Intent(this, AudiobookService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$what · ${(fraction * 100).toInt()}%")
            .setContentText(text)
            .setProgress(1000, (fraction * 1000).toInt(), fraction <= 0f)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Stop", cancel)
            .build()
    }

    private fun fmt(ms: Long): String { val m = ms / 60_000; return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min" }
}
