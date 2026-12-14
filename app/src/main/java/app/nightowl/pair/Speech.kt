package app.nightowl.pair

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Offline speech recognition (Vosk, open source) used only to find your place when switching
 * between an ebook and its audiobook. The small English model (~40 MB) is downloaded once.
 */
object Speech {
    private const val MODEL = "vosk-model-small-en-us-0.15"
    private const val URL_ = "https://alphacephei.com/vosk/models/$MODEL.zip"

    /** null = idle, 0..1 = downloading. */
    private val _download = MutableStateFlow<Float?>(null)
    val download: StateFlow<Float?> = _download

    private var model: org.vosk.Model? = null

    private fun dir(context: Context) = File(context.filesDir, "speech/$MODEL")
    fun isReady(context: Context) = File(dir(context), "conf/model.conf").exists() || File(dir(context), "am/final.mdl").exists()
    fun sizeOnDisk(context: Context): Long = dir(context).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    suspend fun downloadModel(context: Context) = withContext(Dispatchers.IO) {
        if (isReady(context)) return@withContext
        val root = File(context.filesDir, "speech").apply { mkdirs() }
        val tmp = File(root, "$MODEL.zip.part")
        _download.value = 0f
        try {
            val c = URL(URL_).openConnection() as HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            if (c.responseCode !in 200..299) throw IOException("Download failed (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: 41_000_000L
            c.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        _download.value = (done.toFloat() / total).coerceIn(0f, 0.99f)
                    }
                }
            }
            val staging = File(root, "$MODEL.unpack").apply { deleteRecursively(); mkdirs() }
            ZipInputStream(tmp.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(staging, e.name)
                    if (!f.canonicalPath.startsWith(staging.canonicalPath)) continue
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
                }
            }
            val inner = File(staging, MODEL).takeIf { it.isDirectory } ?: staging
            dir(context).deleteRecursively()
            if (!inner.renameTo(dir(context))) throw IOException("Couldn't unpack the speech model")
            staging.deleteRecursively()
        } finally {
            tmp.delete()
            _download.value = null
        }
    }

    fun deleteModel(context: Context) {
        synchronized(this) { model?.close(); model = null }
        File(context.filesDir, "speech").deleteRecursively()
    }

    /** Recognises [pcm] (16 kHz mono); word times are returned relative to [offsetMs]. */
    fun recognise(context: Context, pcm: ShortArray, offsetMs: Long): List<Heard> = synchronized(this) {
        val m = model ?: run {
            runCatching { org.vosk.LibVosk.setLogLevel(org.vosk.LogLevel.WARNINGS) }
            org.vosk.Model(dir(context).absolutePath).also { model = it }
        }
        val rec = org.vosk.Recognizer(m, AudioSnippet.RATE.toFloat())
        try {
            rec.setWords(true)
            val out = ArrayList<Heard>()
            fun take(json: String) {
                val a = JSONObject(json).optJSONArray("result") ?: return
                for (i in 0 until a.length()) {
                    val w = a.getJSONObject(i)
                    out.add(Heard(w.optString("word"), offsetMs + (w.optDouble("start") * 1000).toLong()))
                }
            }
            val chunk = 8000
            var i = 0
            while (i < pcm.size) {
                val n = minOf(chunk, pcm.size - i)
                if (rec.acceptWaveForm(pcm.copyOfRange(i, i + n), n)) take(rec.result)
                i += n
            }
            take(rec.finalResult)
            out
        } finally { rec.close() }
    }
}
