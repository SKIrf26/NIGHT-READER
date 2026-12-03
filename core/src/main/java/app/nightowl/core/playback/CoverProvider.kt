package app.nightowl.core.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.nightowl.core.model.Book
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves book cover images (read-only) so the system media controls, lock screen
 * and Wear OS can show them. Covers are the only thing this provider exposes.
 */
class CoverProvider : ContentProvider() {
    companion object {
        fun uriFor(context: Context, book: Book): Uri? =
            if (book.coverPath == null) null
            else Uri.parse("content://${context.packageName}.covers/${book.id}.jpg")
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val id = uri.lastPathSegment?.removeSuffix(".jpg")?.filter { it.isLetterOrDigit() } ?: throw FileNotFoundException()
        val f = File(context!!.filesDir, "books/$id/cover.jpg")
        if (!f.exists()) throw FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
