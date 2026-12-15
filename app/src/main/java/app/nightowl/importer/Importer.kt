package app.nightowl.importer

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import app.nightowl.core.data.Library
import app.nightowl.core.model.Book
import app.nightowl.core.model.BookContent
import app.nightowl.core.model.BookKind
import app.nightowl.core.model.Track
import app.nightowl.core.model.SyncMap
import app.nightowl.core.sync.KoHash
import com.github.junrar.Junrar
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

object Formats {
    val ebook = setOf("epub", "pdf", "mobi", "azw", "azw3", "kf8", "prc", "pdb", "fb2", "txt", "text", "html", "htm",
        "xhtml", "docx", "odt", "rtf", "md", "markdown")
    val comic = setOf("cbz", "cbr")
    val audio = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "amr", "3gp", "webm")
    val image = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    val all get() = ebook + comic + audio + "zip"
}

data class ImportResult(val added: List<Book>, val errors: List<String>)

object Importer {

    private fun newId() = UUID.randomUUID().toString().replace("-", "").take(12)

    fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path ?: "").name
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "book"
    }

    private fun ext(name: String): String {
        val n = name.lowercase()
        if (n.endsWith(".fb2.zip")) return "fb2.zip"
        return n.substringAfterLast('.', "")
    }

    private fun persist(context: Context, uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private fun copyToFile(context: Context, uri: Uri, dest: File): File {
        context.contentResolver.openInputStream(uri)!!.use { input -> dest.outputStream().use { input.copyTo(it) } }
        return dest
    }

    /** Import any mix of files picked by the user. Several audio files picked together become one audiobook. */
    fun importUris(context: Context, uris: List<Uri>): ImportResult {
        val added = ArrayList<Book>()
        val errors = ArrayList<String>()
        val named = uris.map { it to displayName(context, it) }
        val audio = named.filter { ext(it.second) in Formats.audio }
        if (audio.size > 1) {
            audio.forEach { persist(context, it.first) }
            runCatching {
                added.add(audioBook(context, audio.sortedWith { a, b -> TextUtil.naturalCompare(a.second, b.second) }, null))
            }.onFailure { errors.add("Audiobook: ${it.message}") }
        }
        for ((uri, name) in named) {
            if (audio.size > 1 && (uri to name) in audio) continue
            try {
                persist(context, uri)
                importOne(context, uri, name)?.let { added.add(it) } ?: errors.add("$name: unsupported file type")
            } catch (e: UnsupportedBookException) {
                errors.add("$name: ${e.message}")
            } catch (e: Throwable) {
                errors.add("$name: couldn't be opened (${e.javaClass.simpleName})")
            }
        }
        return ImportResult(added, errors)
    }

    private fun importOne(context: Context, uri: Uri, name: String): Book? {
        val e = ext(name)
        return when {
            e in Formats.audio -> audioBook(context, listOf(uri to name), null)
            e in Formats.comic -> comic(context, uri, name, e)
            e == "zip" -> zipArchive(context, uri, name)
            e in Formats.ebook || e == "fb2.zip" -> ebook(context, uri, name, e)
            else -> null
        }
    }

    private fun ebook(context: Context, uri: Uri, name: String, e: String): Book {
        val id = newId()
        val dir = Library.bookDir(id)
        try {
            val local = copyToFile(context, uri, File(dir, "source.$e".replace("fb2.zip", "fb2.zip")))
            val parsed = when (e) {
                "epub" -> EpubParser.parse(local)
                "pdf" -> PdfParser.parse(context, local)
                "mobi", "azw", "azw3", "kf8", "prc", "pdb" -> MobiParser.parse(local)
                "fb2", "fb2.zip" -> Fb2Parser.parse(local)
                "html", "htm", "xhtml" -> DocParser.parseHtml(local)
                "docx" -> DocParser.parseDocx(local)
                "odt" -> DocParser.parseOdt(local)
                "rtf" -> PlainParser.parseRtf(local)
                "md", "markdown" -> PlainParser.parseMarkdown(local)
                else -> PlainParser.parseTxt(local)
            }
            if (parsed.chapters.isEmpty()) throw UnsupportedBookException("No readable text found")
            val hash = runCatching { KoHash.partialMd5(local) }.getOrNull()
            val narration = parsed.narration?.let { n -> runCatching { extractNarration(local, n, dir) }.getOrNull() }
            // keep PDFs for page view; other sources are no longer needed once parsed
            if (e != "pdf") local.delete() else local.renameTo(File(dir, "book.pdf"))
            val cover = TextUtil.saveCover(parsed.cover, dir) ?: parsed.coverBitmap?.let { TextUtil.saveBitmap(it, dir) }
            val content = BookContent(parsed.chapters)
            Library.saveContent(id, content)
            parsed.xpointers?.let { xp ->
                runCatching { File(dir, "xp.json").writeText(org.json.JSONArray(xp.map { org.json.JSONArray(it) }).toString()) }
            }
            val book = Book(
                id = id,
                title = parsed.title?.takeIf { it.isNotBlank() }?.trim() ?: name.substringBeforeLast('.'),
                author = parsed.author?.trim() ?: "",
                format = e.uppercase(),
                kind = BookKind.EBOOK,
                source = uri.toString(),
                coverPath = cover,
                chapterTitles = parsed.chapters.map { it.title },
                totalChars = parsed.chapters.sumOf { it.charCount.toLong() },
                tracks = narration ?: emptyList(),
                docHash = hash,
            )
            Library.upsert(book)
            return book
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    private fun comic(context: Context, uri: Uri, name: String, e: String): Book {
        val id = newId()
        val dir = Library.bookDir(id)
        val pagesDir = File(dir, "pages").apply { mkdirs() }
        try {
            val local = copyToFile(context, uri, File(dir, "source.$e"))
            // go by what the file really is: many .cbr files are zips and some .cbz files are RARs
            val magic = local.inputStream().use { val b = ByteArray(4); it.read(b); b }
            val isRar = magic[0] == 'R'.code.toByte() && magic[1] == 'a'.code.toByte() && magic[2] == 'r'.code.toByte()
            if (isRar) try { Junrar.extract(local, pagesDir) } catch (x: Exception) {
                throw UnsupportedBookException("Couldn't open this CBR (newer RAR5 comics aren't supported yet; a CBZ copy will work)")
            }
            else ZipFile(local).use { z ->
                z.entries().asSequence().filter { !it.isDirectory && it.name.substringAfterLast('.').lowercase() in Formats.image }
                    .forEach { entry ->
                        val out = File(pagesDir, entry.name.replace('/', '_'))
                        z.getInputStream(entry).use { i -> out.outputStream().use { i.copyTo(it) } }
                    }
            }
            local.delete()
            val pages = pagesDir.walkTopDown().filter { it.isFile && it.extension.lowercase() in Formats.image }
                .map { it.absolutePath }.sortedWith(TextUtil.naturalOrder).toList()
            if (pages.isEmpty()) throw UnsupportedBookException("No images found in comic archive")
            Library.saveContent(id, BookContent(emptyList(), pages))
            val cover = TextUtil.saveCover(File(pages.first()).readBytes(), dir)
            val book = Book(id = id, title = name.substringBeforeLast('.'), format = e.uppercase(), kind = BookKind.COMIC,
                source = uri.toString(), coverPath = cover, chapterTitles = pages.indices.map { "Page ${it + 1}" })
            Library.upsert(book)
            return book
        } catch (t: Throwable) {
            dir.deleteRecursively(); throw t
        }
    }

    /** A zip of mp3s becomes an audiobook; a zip of images becomes a comic. */
    private fun zipArchive(context: Context, uri: Uri, name: String): Book {
        val id = newId()
        val dir = Library.bookDir(id)
        val local = copyToFile(context, uri, File(context.cacheDir, "import-$id.zip"))
        try {
            ZipFile(local).use { z ->
                val entries = z.entries().asSequence().filter { !it.isDirectory }.toList()
                val audio = entries.filter { it.name.substringAfterLast('.').lowercase() in Formats.audio }
                if (audio.isNotEmpty()) {
                    val audioDir = File(dir, "audio").apply { mkdirs() }
                    val files = audio.map { entry ->
                        val out = File(audioDir, entry.name.replace('/', '_'))
                        z.getInputStream(entry).use { i -> out.outputStream().use { i.copyTo(it) } }
                        out
                    }.sortedWith { a, b -> TextUtil.naturalCompare(a.name, b.name) }
                    val coverEntry = entries.firstOrNull { it.name.substringAfterLast('.').lowercase() in Formats.image }
                    val coverBytes = coverEntry?.let { e -> z.getInputStream(e).use { it.readBytes() } }
                    return audioBook(context, files.map { Uri.fromFile(it) to it.name }, name.substringBeforeLast('.'),
                        presetId = id, presetCover = coverBytes)
                }
            }
            dir.deleteRecursively()
            return comic(context, Uri.fromFile(local), name, "cbz")
        } finally {
            local.delete()
        }
    }

    /** Builds one audiobook from many audio files, played in the given order. */
    /** Copies an EPUB's read-along audio out of the zip and saves the text/audio sync map. */
    private fun extractNarration(epub: File, n: Narration, dir: File): List<Track> {
        val out = File(dir, "narration").apply { mkdirs() }
        val tracks = java.util.zip.ZipFile(epub).use { zip ->
            n.audio.mapIndexed { i, path ->
                val entry = zip.getEntry(path) ?: zip.entries().asSequence().first { it.name.equals(path, true) }
                val ext = path.substringAfterLast('.', "mp3").lowercase().filter { it.isLetterOrDigit() }.take(4)
                val f = File(out, "%03d.%s".format(i, ext))
                zip.getInputStream(entry).use { inp -> f.outputStream().use { inp.copyTo(it) } }
                val mmr = MediaMetadataRetriever()
                val dur = try { mmr.setDataSource(f.path); mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L }
                    catch (_: Exception) { 0L } finally { runCatching { mmr.release() } }
                Track(Uri.fromFile(f).toString(), "Narration ${i + 1}", dur)
            }
        }
        SyncMap(n.clips).save(File(dir, "sync.json"))
        return tracks
    }

    fun audioBook(
        context: Context,
        files: List<Pair<Uri, String>>,
        folderTitle: String?,
        presetId: String? = null,
        presetCover: ByteArray? = null,
        folderCover: Uri? = null,
    ): Book {
        val id = presetId ?: newId()
        val dir = Library.bookDir(id)
        var album: String? = null
        var artist: String? = null
        var art: ByteArray? = presetCover
        val tracks = files.mapIndexed { i, (uri, name) ->
            val mmr = MediaMetadataRetriever()
            try {
                if (uri.scheme == "file") mmr.setDataSource(uri.path) else mmr.setDataSource(context, uri)
                val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (album == null) album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                if (artist == null) artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                if (art == null && i < 3) art = mmr.embeddedPicture
                val t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                Track(uri.toString(), t?.takeIf { it.isNotBlank() && files.size > 1 } ?: name.substringBeforeLast('.'), dur)
            } catch (e: Exception) {
                Track(uri.toString(), name.substringBeforeLast('.'), 0L)
            } finally {
                runCatching { mmr.release() }
            }
        }
        if (art == null && folderCover != null) art = runCatching {
            context.contentResolver.openInputStream(folderCover)?.use { it.readBytes() }
        }.getOrNull()
        val cover = TextUtil.saveCover(art, dir)
        val title = album?.takeIf { it.isNotBlank() } ?: folderTitle ?: files.first().second.substringBeforeLast('.')
        val book = Book(
            id = id, title = title, author = artist ?: "", format = files.first().second.substringAfterLast('.').uppercase(),
            kind = BookKind.AUDIO, source = files.first().first.toString(), coverPath = cover,
            chapterTitles = tracks.map { it.title }, tracks = tracks,
        )
        Library.upsert(book)
        return book
    }

    /**
     * Import a whole folder. Every folder that contains audio files becomes one audiobook
     * (files played in name order); every ebook file inside is imported on its own.
     */
    fun importFolder(context: Context, tree: Uri): ImportResult {
        persist(context, tree)
        val root = DocumentFile.fromTreeUri(context, tree) ?: return ImportResult(emptyList(), listOf("Folder can't be read"))
        val added = ArrayList<Book>()
        val errors = ArrayList<String>()
        val discRe = Regex("(?i)^(cd|disc|disk|part|pt|vol|volume|book|teil|tome)?[\\s._-]*\\d+.*$")
        fun audioIn(d: DocumentFile) = d.listFiles().filter { it.isFile && ext(it.name ?: "") in Formats.audio }
            .sortedWith { a, b -> TextUtil.naturalCompare(a.name ?: "", b.name ?: "") }
        fun coverIn(kids: List<DocumentFile>) = kids.firstOrNull { it.isFile && ext(it.name ?: "") in Formats.image &&
            (it.name ?: "").lowercase().let { n -> n.startsWith("cover") || n.startsWith("folder") || n.startsWith("front") } }
            ?: kids.firstOrNull { it.isFile && ext(it.name ?: "") in Formats.image }
        fun walk(dir: DocumentFile, depth: Int) {
            val kids = dir.listFiles().toList()
            val subdirs = kids.filter { it.isDirectory }.sortedWith { a, b -> TextUtil.naturalCompare(a.name ?: "", b.name ?: "") }
            var audio = kids.filter { it.isFile && ext(it.name ?: "") in Formats.audio }
                .sortedWith { a, b -> TextUtil.naturalCompare(a.name ?: "", b.name ?: "") }
            // "CD 1", "CD 2"… (or Disc / Part) folders with only audio: one audiobook, discs in order
            val discs = if (audio.isEmpty() && subdirs.size >= 2 && subdirs.all { discRe.matches(it.name ?: "") })
                subdirs.map { it to audioIn(it) }.takeIf { l -> l.all { it.second.isNotEmpty() } } else null
            if (discs != null) audio = discs.flatMap { it.second }
            if (audio.isNotEmpty()) {
                val cover = coverIn(kids) ?: discs?.firstNotNullOfOrNull { coverIn(it.first.listFiles().toList()) }
                runCatching {
                    added.add(audioBook(context, audio.map { it.uri to (it.name ?: "track") }, dir.name, folderCover = cover?.uri))
                }.onFailure { errors.add("${dir.name}: ${it.message}") }
            }
            kids.filter { it.isFile && (it.name ?: "").lowercase().let { n -> ext(n) in Formats.ebook || ext(n) in Formats.comic ||
                n.endsWith(".zip") } }
                .forEach { f ->
                    try { importOne(context, f.uri, f.name ?: "book")?.let { added.add(it) } }
                    catch (e: Throwable) { errors.add("${f.name}: ${e.message ?: "couldn't be opened"}") }
                }
            if (depth < 6) subdirs.filter { d -> discs?.none { it.first == d } ?: true }.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return ImportResult(added, errors)
    }
}
