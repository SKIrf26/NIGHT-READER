package app.nightowl.wear

import android.net.Uri
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.wear.WearPaths
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.File

/** Receives books sent from the phone ("Send to watch"). */
class WatchListenerService : WearableListenerService() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val path = channel.path
        val client = Wearable.getChannelClient(applicationContext)
        val ctx = applicationContext
        Library.init(ctx)
        scope.launch {
            try {
                val input = client.getInputStream(channel).await()
                when {
                    path.startsWith(WearPaths.FILE_PREFIX) -> {
                        val rest = path.removePrefix(WearPaths.FILE_PREFIX)
                        val id = rest.substringBefore('/')
                        val name = rest.substringAfter('/').replace("/", "_").replace("..", "_")
                        val out = File(Library.bookDir(id), name)
                        input.use { i -> out.outputStream().use { i.copyTo(it, 64 * 1024) } }
                    }
                    path.startsWith(WearPaths.DONE_PREFIX) -> {
                        val json = input.use { String(it.readBytes()) }
                        val sent = Book.fromJson(JSONObject(json))
                        val dir = Library.bookDir(sent.id)
                        val cover = File(dir, "cover.jpg").takeIf { it.exists() }?.absolutePath
                        val book = sent.copy(
                            tracks = sent.tracks.map { it.copy(uri = Uri.fromFile(File(dir, it.uri)).toString()) },
                            coverPath = cover,
                            bookmarks = emptyList(),
                            onWatch = true,
                            position = if (Library.get(sent.id) != null) Library.get(sent.id)!!.position else sent.position,
                        )
                        // Force the text cache to reload from the received content.json
                        Library.upsert(book)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { client.close(channel).await() }
            }
        }
    }
}
