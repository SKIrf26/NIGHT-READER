package app.nightowl.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A tiny HTTP server that lets Chromecast speakers on the same Wi-Fi fetch audio
 * from this phone. Only files registered for the current cast are served, under a
 * random secret path, and only while casting.
 */
class LocalMediaServer(private val context: Context) {
    private sealed class Source(val mime: String) {
        class FileSource(val file: File, mime: String) : Source(mime)
        class UriSource(val uri: Uri, mime: String) : Source(mime)
        /** A file elsewhere on the internet, fetched through a link made fresh on each request. */
        class RemoteSource(val link: () -> String, mime: String) : Source(mime)
    }

    private val routes = ConcurrentHashMap<String, Source>()
    private val pool = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null
    private val token = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    val running: Boolean get() = server?.isClosed == false

    fun start(): Boolean {
        if (running) return true
        return try {
            val s = ServerSocket(0)
            server = s
            Thread({ acceptLoop(s) }, "cast-http").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        routes.clear()
    }

    fun clear() = routes.clear()

    fun serveFile(path: String, file: File, mime: String): String {
        routes[path] = Source.FileSource(file, mime); return url(path)
    }

    fun serveUri(path: String, uri: Uri, mime: String): String {
        if (uri.scheme == "file") return serveFile(path, File(uri.path ?: ""), mime)
        routes[path] = Source.UriSource(uri, mime); return url(path)
    }

    /** Relays a cloud file to the speaker, so its short-lived download link never expires mid-book. */
    fun serveRemote(path: String, mime: String, link: () -> String): String {
        routes[path] = Source.RemoteSource(link, mime); return url(path)
    }

    private fun url(path: String) = "http://${lanAddress() ?: "127.0.0.1"}:${server?.localPort ?: 0}/$token/$path"

    /** The phone's Wi-Fi address that speakers can reach. */
    fun lanAddress(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val client = try { s.accept() } catch (e: Exception) { break }
            pool.execute { runCatching { handle(client) }; runCatching { client.close() } }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 30_000
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0) ?: return
        val rawPath = parts.getOrNull(1)?.substringBefore('?') ?: return
        val out = client.getOutputStream()
        val prefix = "/$token/"
        val src = if (rawPath.startsWith(prefix)) routes[Uri.decode(rawPath.removePrefix(prefix))] else null
        if (src == null || (method != "GET" && method != "HEAD")) {
            writeHead(out, "404 Not Found", "text/plain", 0, null); return
        }

        if (src is Source.RemoteSource) { relay(src, method, headers["range"], out); return }

        var input: InputStream? = null
        var raf: RandomAccessFile? = null
        try {
            val length: Long
            when (src) {
                is Source.FileSource -> { raf = RandomAccessFile(src.file, "r"); length = raf.length() }
                is Source.RemoteSource -> return
            is Source.UriSource -> {
                    val afd = context.contentResolver.openAssetFileDescriptor(src.uri, "r")
                        ?: run { writeHead(out, "404 Not Found", "text/plain", 0, null); return }
                    length = afd.length
                    input = afd.createInputStream()
                }
            }
            var start = 0L
            var end = if (length > 0) length - 1 else -1L
            var partial = false
            val range = headers["range"]
            if (range != null && length > 0 && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").substringBefore(',')
                val a = spec.substringBefore('-'); val b = spec.substringAfter('-')
                if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), length - 1) }
                else if (b.isNotEmpty()) { start = (length - b.toLong()).coerceAtLeast(0) }
                if (start > end) { writeHead(out, "416 Range Not Satisfiable", src.mime, 0, "bytes */$length"); return }
                partial = true
            }
            val count = if (length > 0) end - start + 1 else -1L
            writeHead(out, if (partial) "206 Partial Content" else "200 OK", src.mime, count,
                if (partial) "bytes $start-$end/$length" else null)
            if (method == "HEAD") return
            val buf = ByteArray(64 * 1024)
            if (raf != null) {
                raf.seek(start)
                var left = count
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n); left -= n
                }
            } else {
                val ins = input!!
                var skip = start
                while (skip > 0) { val k = ins.skip(skip); if (k <= 0) break; skip -= k }
                var left = if (count >= 0) count else Long.MAX_VALUE
                while (left > 0) {
                    val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n); left -= n
                }
            }
            out.flush()
        } finally {
            runCatching { input?.close() }
            runCatching { raf?.close() }
        }
    }

    private fun relay(src: Source.RemoteSource, method: String, range: String?, out: OutputStream) {
        val c = java.net.URL(src.link()).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        if (range != null) c.setRequestProperty("Range", range)
        if (method == "HEAD") c.requestMethod = "HEAD"
        val code = c.responseCode
        val status = when (code) { 206 -> "206 Partial Content"; 200 -> "200 OK"; 416 -> "416 Range Not Satisfiable"; else -> "502 Bad Gateway" }
        writeHead(out, status, src.mime, c.contentLengthLong, c.getHeaderField("Content-Range"))
        if (method == "HEAD" || code !in 200..299) { c.disconnect(); return }
        c.inputStream.use { it.copyTo(out, 64 * 1024) }
        out.flush()
    }

    private fun writeHead(out: OutputStream, status: String, mime: String, length: Long, contentRange: String?) {
        val sb = StringBuilder("HTTP/1.1 $status\r\n")
            .append("Content-Type: $mime\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("Connection: close\r\n")
        if (length >= 0) sb.append("Content-Length: $length\r\n")
        if (contentRange != null) sb.append("Content-Range: $contentRange\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }
}
