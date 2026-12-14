package app.nightowl

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves what went wrong when the app stops unexpectedly, so a tester can send it on the next launch.
 * Only the error and phone model are saved; no book text or personal data.
 */
object CrashLog {
    private lateinit var file: File

    fun install(context: Context) {
        file = File(context.filesDir, "last-crash.txt")
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                file.writeText(buildString {
                    append("Night Reader $version crash report\n")
                    append("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
                    append("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}\n")
                    append("Thread: ${thread.name}\n\n")
                    append(error.stackTraceToString().take(12_000))
                })
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun pending(): String? = runCatching { if (file.exists()) file.readText() else null }.getOrNull()
    fun clear() { runCatching { file.delete() } }
}
