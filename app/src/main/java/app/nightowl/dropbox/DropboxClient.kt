package app.nightowl.dropbox

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import app.nightowl.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class DbxEntry(
    val name: String,
    val path: String,      // path_display
    val id: String,        // "id:..."
    val folder: Boolean,
    val size: Long,
)

class DropboxException(msg: String, val code: Int = 0) : IOException(msg)

/**
 * Minimal Dropbox API client: sign-in with OAuth 2 PKCE (no secret in the app),
 * browse folders, download files, and read/write one small progress file.
 */
object DropboxClient {
    const val REDIRECT = "nightreader-dropbox://auth"
    private const val SCOPES = "account_info.read files.metadata.read files.content.read files.content.write"

    private lateinit var sp: SharedPreferences
    private val _account = MutableStateFlow<String?>(null)
    /** Display name of the linked Dropbox account, or null when not connected. */
    val account: StateFlow<String?> = _account

    val appKey: String get() = BuildConfig.DROPBOX_APP_KEY
    val configured: Boolean get() = appKey.isNotBlank()
    val connected: Boolean get() = sp.getString("refresh", null) != null

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("dropbox", Context.MODE_PRIVATE)
        if (connected) _account.value = sp.getString("name", "Dropbox")
    }

    // ------------------------------------------------------------------ sign-in

    /** Opens Dropbox in the browser. With [redirect] false, Dropbox shows a code to paste instead. */
    fun startLogin(context: Context, redirect: Boolean = true) {
        val verifier = ByteArray(48).also { SecureRandom().nextBytes(it) }
            .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        sp.edit().putString("verifier", verifier).putBoolean("usedRedirect", redirect).apply()
        val url = StringBuilder("https://www.dropbox.com/oauth2/authorize?response_type=code")
            .append("&client_id=").append(enc(appKey))
            .append("&code_challenge=").append(challenge)
            .append("&code_challenge_method=S256")
            .append("&token_access_type=offline")
            .append("&scope=").append(enc(SCOPES))
        if (redirect) url.append("&redirect_uri=").append(enc(REDIRECT))
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Finishes sign-in with the code Dropbox returned (by redirect or pasted by the user). */
    suspend fun finishLogin(code: String) = withContext(Dispatchers.IO) {
        val verifier = sp.getString("verifier", null) ?: throw DropboxException("Start the sign-in again")
        val form = StringBuilder("grant_type=authorization_code")
            .append("&code=").append(enc(code.trim()))
            .append("&client_id=").append(enc(appKey))
            .append("&code_verifier=").append(enc(verifier))
        if (sp.getBoolean("usedRedirect", true)) form.append("&redirect_uri=").append(enc(REDIRECT))
        val json = tokenRequest(form.toString())
        val refresh = json.optString("refresh_token").ifBlank { throw DropboxException("Dropbox didn't allow offline access") }
        saveAccess(json)
        sp.edit().putString("refresh", refresh).remove("verifier").apply()
        val name = runCatching {
            JSONObject(rpc("users/get_current_account", null)).getJSONObject("name").optString("display_name")
        }.getOrNull() ?: "Dropbox"
        sp.edit().putString("name", name).apply()
        _account.value = name
    }

    fun signOut() {
        sp.edit().clear().apply()
        _account.value = null
    }

    private fun saveAccess(json: JSONObject) {
        sp.edit()
            .putString("access", json.getString("access_token"))
            .putLong("expires", System.currentTimeMillis() + json.optLong("expires_in", 14_000) * 1000L - 60_000L)
            .apply()
    }

    private fun tokenRequest(form: String): JSONObject {
        val c = URL("https://api.dropboxapi.com/oauth2/token").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(form.toByteArray()) }
        val body = readBody(c)
        if (c.responseCode != 200) throw DropboxException("Dropbox sign-in failed: ${errorSummary(body)}", c.responseCode)
        return JSONObject(body)
    }

    private fun accessToken(): String {
        val refresh = sp.getString("refresh", null) ?: throw DropboxException("Connect Dropbox first", 401)
        val access = sp.getString("access", null)
        if (access != null && System.currentTimeMillis() < sp.getLong("expires", 0)) return access
        saveAccess(tokenRequest("grant_type=refresh_token&refresh_token=${enc(refresh)}&client_id=${enc(appKey)}"))
        return sp.getString("access", null)!!
    }

    // ------------------------------------------------------------------ files

    suspend fun list(path: String): List<DbxEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<DbxEntry>()
        var res = JSONObject(rpc("files/list_folder", JSONObject().put("path", path).put("limit", 2000)))
        while (true) {
            val arr = res.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val tag = e.optString(".tag")
                if (tag != "file" && tag != "folder") continue
                out.add(DbxEntry(e.optString("name"), e.optString("path_display"), e.optString("id"), tag == "folder", e.optLong("size")))
            }
            if (!res.optBoolean("has_more")) break
            res = JSONObject(rpc("files/list_folder/continue", JSONObject().put("cursor", res.getString("cursor"))))
        }
        out
    }

    /** Every file and folder under [path], at any depth. Empty if the folder doesn't exist. */
    suspend fun listRecursive(path: String): List<DbxEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<DbxEntry>()
        var res = try {
            JSONObject(rpc("files/list_folder", JSONObject().put("path", path).put("recursive", true).put("limit", 2000)))
        } catch (e: DropboxException) {
            if (e.code == 409) return@withContext out else throw e
        }
        while (true) {
            val arr = res.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val tag = e.optString(".tag")
                if (tag != "file" && tag != "folder") continue
                out.add(DbxEntry(e.optString("name"), e.optString("path_display"), e.optString("id"), tag == "folder", e.optLong("size")))
            }
            if (!res.optBoolean("has_more")) break
            res = JSONObject(rpc("files/list_folder/continue", JSONObject().put("cursor", res.getString("cursor"))))
        }
        out
    }

    /** Creates a folder (does nothing if it's already there). */
    suspend fun createFolder(path: String) = withContext(Dispatchers.IO) {
        try { rpc("files/create_folder_v2", JSONObject().put("path", path).put("autorename", false)) }
        catch (e: DropboxException) { if (e.code != 409) throw e }
    }

    /** Downloads a file. [onProgress] gets bytes written so far. */
    suspend fun download(pathOrId: String, dest: File, onProgress: (Long) -> Unit = {}) = withContext(Dispatchers.IO) {
        val c = content("files/download", JSONObject().put("path", pathOrId))
        if (c.responseCode != 200) throw DropboxException("Download failed: ${errorSummary(readBody(c))}", c.responseCode)
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".part")
        c.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(128 * 1024)
                var total = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (total - lastReport > 512 * 1024) { onProgress(total); lastReport = total }
                }
                onProgress(total)
            }
        }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private val links = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * A direct https link to a file, valid for about 4 hours (cached for 3).
     * Blocking: call from a background thread.
     */
    fun tempLinkBlocking(pathOrId: String): String {
        links[pathOrId]?.let { (link, at) -> if (System.currentTimeMillis() - at < 3 * 3600_000L) return link }
        val link = JSONObject(rpc("files/get_temporary_link", JSONObject().put("path", pathOrId))).getString("link")
        links[pathOrId] = link to System.currentTimeMillis()
        return link
    }

    /** Reads a small text file, or null if it doesn't exist yet. */
    suspend fun readText(path: String): String? = withContext(Dispatchers.IO) {
        val c = content("files/download", JSONObject().put("path", path))
        when (c.responseCode) {
            200 -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            409 -> { readBody(c); null } // path/not_found
            else -> throw DropboxException("Dropbox read failed: ${errorSummary(readBody(c))}", c.responseCode)
        }
    }

    suspend fun writeText(path: String, text: String) = withContext(Dispatchers.IO) {
        val arg = JSONObject().put("path", path).put("mode", "overwrite").put("mute", true).put("autorename", false)
        val c = open("https://content.dropboxapi.com/2/files/upload")
        c.setRequestProperty("Dropbox-API-Arg", headerJson(arg))
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.doOutput = true
        c.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        val body = readBody(c)
        if (c.responseCode != 200) throw DropboxException("Dropbox save failed: ${errorSummary(body)}", c.responseCode)
    }

    // ------------------------------------------------------------------ http helpers

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("Authorization", "Bearer ${accessToken()}")
        return c
    }

    private fun rpc(endpoint: String, body: JSONObject?): String {
        val c = open("https://api.dropboxapi.com/2/$endpoint")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val text = readBody(c)
        if (c.responseCode == 401) { sp.edit().remove("access").apply() }
        if (c.responseCode != 200) throw DropboxException("Dropbox error: ${errorSummary(text)}", c.responseCode)
        return text
    }

    private fun content(endpoint: String, arg: JSONObject): HttpURLConnection {
        val c = open("https://content.dropboxapi.com/2/$endpoint")
        c.setRequestProperty("Dropbox-API-Arg", headerJson(arg))
        return c
    }

    private fun readBody(c: HttpURLConnection): String = runCatching {
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
    }.getOrDefault("")

    private fun errorSummary(body: String): String =
        runCatching { JSONObject(body).optString("error_summary").ifBlank { JSONObject(body).optString("error_description") } }
            .getOrNull()?.ifBlank { null } ?: body.take(120)

    /** HTTP headers must be ASCII: escape everything else as \\uXXXX. */
    private fun headerJson(o: JSONObject): String {
        val s = o.toString()
        val sb = StringBuilder(s.length)
        for (ch in s) if (ch.code < 128) sb.append(ch) else sb.append("\\u%04x".format(ch.code))
        return sb.toString()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
