package app.nightowl.wear

import android.content.Context
import android.net.Uri
import app.nightowl.core.wear.WearPaths
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray

data class PhoneNow(
    val bookId: String = "",
    val title: String = "",
    val author: String = "",
    val chapter: String = "",
    val playing: Boolean = false,
    val speed: Float = 1f,
    val progress: Float = 0f,
    val sleepActive: Boolean = false,
    val sleepEoc: Boolean = false,
    val sleepEndsAt: Long = 0L,
)

data class PhoneBook(val id: String, val title: String, val author: String, val progress: Float, val audio: Boolean)

/** Watch side of the phone connection: reads phone playback state, sends remote commands. */
object PhoneLink : DataClient.OnDataChangedListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _now = MutableStateFlow(PhoneNow())
    val now: StateFlow<PhoneNow> = _now
    private val _books = MutableStateFlow<List<PhoneBook>>(emptyList())
    val books: StateFlow<List<PhoneBook>> = _books
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected
    private lateinit var app: Context

    fun start(context: Context) {
        app = context.applicationContext
        Wearable.getDataClient(app).addListener(this)
        scope.launch {
            runCatching {
                val items = Wearable.getDataClient(app).dataItems.await()
                try { items.forEach { apply(it) } } finally { items.release() }
            }
            refreshConnection()
            send("refresh")
        }
    }

    fun stop() { runCatching { Wearable.getDataClient(app).removeListener(this) } }

    suspend fun refreshConnection() {
        _connected.value = runCatching { Wearable.getNodeClient(app).connectedNodes.await().isNotEmpty() }.getOrDefault(false)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        try { events.forEach { apply(it.dataItem) } } finally { events.release() }
    }

    private fun apply(item: DataItem) {
        val path = item.uri.path ?: return
        val map = DataMapItem.fromDataItem(item).dataMap
        when (path) {
            WearPaths.NOW -> _now.value = PhoneNow(
                bookId = map.getString("bookId", ""), title = map.getString("title", ""), author = map.getString("author", ""),
                chapter = map.getString("chapter", ""), playing = map.getBoolean("playing"), speed = map.getFloat("speed", 1f),
                progress = map.getFloat("progress"), sleepActive = map.getBoolean("sleepActive"),
                sleepEoc = map.getBoolean("sleepEoc"), sleepEndsAt = map.getLong("sleepEndsAt"),
            )
            WearPaths.LIBRARY -> runCatching {
                val arr = JSONArray(map.getString("json", "[]"))
                _books.value = List(arr.length()) {
                    val o = arr.getJSONObject(it)
                    PhoneBook(o.getString("id"), o.optString("title"), o.optString("author"), o.optDouble("progress").toFloat(), o.optBoolean("audio"))
                }
            }
        }
    }

    /** Sends a command to the phone, e.g. "toggle", "sleep:30", "open:<id>". */
    fun send(cmd: String) {
        scope.launch {
            runCatching {
                val nodes = Wearable.getNodeClient(app).connectedNodes.await()
                _connected.value = nodes.isNotEmpty()
                nodes.forEach { Wearable.getMessageClient(app).sendMessage(it.id, WearPaths.CMD, cmd.toByteArray()).await() }
            }
        }
    }

    @Suppress("unused")
    private fun uriFor(path: String) = Uri.Builder().scheme("wear").path(path).build()
}
