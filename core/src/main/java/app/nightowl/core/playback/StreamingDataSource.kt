package app.nightowl.core.playback

import android.content.Context
import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException

/**
 * Plays local files directly, and "cloud" tracks (uri scheme [CLOUD_SCHEME], e.g.
 * dropbox:id:abc#Part 1.mp3) by streaming them through a fresh download link, keeping
 * recently played audio in a size-limited cache so rewinding doesn't download again.
 */
object StreamingDataSource {
    const val CLOUD_SCHEME = "dropbox"
    private const val CACHE_BYTES = 600L * 1024 * 1024

    /** Turns a cloud uri into a short-lived https link. Set by the phone app. Runs on a background thread. */
    @Volatile var resolver: ((Uri) -> String)? = null

    private var cache: SimpleCache? = null

    fun isCloud(uri: Uri) = uri.scheme == CLOUD_SCHEME
    fun isCloud(uri: String) = uri.startsWith("$CLOUD_SCHEME:")

    fun factory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        val local = DefaultDataSource.Factory(app)
        val resolving = ResolvingDataSource.Factory(DefaultDataSource.Factory(app)) { spec ->
            if (!isCloud(spec.uri)) spec
            else {
                val r = resolver ?: throw IOException("Connect Dropbox to play this book")
                spec.withUri(Uri.parse(r(spec.uri)))
            }
        }
        val c = cache ?: SimpleCache(File(app.cacheDir, "stream-cache"), LeastRecentlyUsedCacheEvictor(CACHE_BYTES),
            StandaloneDatabaseProvider(app)).also { cache = it }
        val cached = CacheDataSource.Factory()
            .setCache(c)
            .setUpstreamDataSourceFactory(resolving)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory { Routing(local.createDataSource(), cached.createDataSource()) }
    }

    /** Sends cloud uris through the cache + resolver, everything else straight to the file. */
    private class Routing(private val local: DataSource, private val cloud: DataSource) : DataSource {
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            local.addTransferListener(transferListener)
            cloud.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val ds = if (isCloud(dataSpec.uri)) cloud else local
            current = ds
            return ds.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            try { current?.close() } finally { current = null }
        }
    }
}
