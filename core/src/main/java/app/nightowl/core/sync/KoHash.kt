package app.nightowl.core.sync

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * KOReader's document id ("partial MD5"): MD5 of 1 KB samples taken at offsets
 * 0, 1K, 4K, 16K … 1K·4^10. Same algorithm as KOReader, Readest and other KOSync clients,
 * so the same file gets the same id everywhere.
 */
object KoHash {
    private fun offsets() = (-1..10).map { i -> if (i < 0) 0L else 1024L shl (2 * i) }

    fun partialMd5(file: File): String = RandomAccessFile(file, "r").use { raf ->
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(1024)
        val size = raf.length()
        for (off in offsets()) {
            if (off >= size) break
            raf.seek(off)
            val n = raf.read(buf, 0, 1024)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Same, from a stream (skips forward; used for files we only have a content:// uri for). */
    fun partialMd5(input: InputStream): String = input.use { inp ->
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(1024)
        var pos = 0L
        for (off in offsets()) {
            while (pos < off) { val s = inp.skip(off - pos); if (s <= 0) { if (inp.read() < 0) return@use md.hex(); pos++ } else pos += s }
            var n = 0
            while (n < 1024) { val r = inp.read(buf, n, 1024 - n); if (r < 0) break; n += r }
            if (n <= 0) break
            md.update(buf, 0, n); pos += n
            if (n < 1024) break
        }
        md.hex()
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
