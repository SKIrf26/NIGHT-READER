package app.nightowl.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import app.nightowl.core.model.Chapter
import app.nightowl.core.model.SyncMap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

/** Result of parsing an ebook file. */
class Parsed(
    val title: String?,
    val author: String?,
    val chapters: List<Chapter>,
    val cover: ByteArray? = null,
    val coverBitmap: Bitmap? = null,
    /** EPUB 3 Media Overlay narration: zip paths of the audio files, and the clips linking them to the text. */
    val narration: Narration? = null,
    /** EPUB only: a KOReader xpointer for every paragraph, so KOReader sync lands on the same paragraph. */
    val xpointers: List<List<String>>? = null,
)

class Narration(val audio: List<String>, val clips: List<SyncMap.Clip>)

class UnsupportedBookException(msg: String) : Exception(msg)

private fun xml(text: String): Document = Jsoup.parse(text, "", Parser.xmlParser())

private fun ZipFile.text(path: String): String? {
    val e = getEntry(path) ?: entries().asSequence().firstOrNull { it.name.equals(path, true) } ?: return null
    return getInputStream(e).use { TextUtil.decode(it.readBytes()) }
}

private fun ZipFile.bytes(path: String): ByteArray? {
    val e = getEntry(path) ?: entries().asSequence().firstOrNull { it.name.equals(path, true) } ?: return null
    return getInputStream(e).use { it.readBytes() }
}

private fun resolve(base: String, href: String): String {
    val clean = runCatching { URLDecoder.decode(href.substringBefore('#'), "UTF-8") }.getOrDefault(href.substringBefore('#'))
    val parts = (if (base.isEmpty()) clean else "$base/$clean").split('/')
    val stack = ArrayDeque<String>()
    for (p in parts) when (p) {
        "", "." -> {}
        ".." -> if (stack.isNotEmpty()) stack.removeLast()
        else -> stack.addLast(p)
    }
    return stack.joinToString("/")
}

// ============================================================================ EPUB
object EpubParser {
    fun parse(file: File): Parsed = ZipFile(file).use { zip ->
        val container = zip.text("META-INF/container.xml") ?: throw UnsupportedBookException("Not a valid EPUB (no container.xml)")
        val opfPath = xml(container).getElementsByTag("rootfile").firstOrNull()?.attr("full-path")
            ?: throw UnsupportedBookException("EPUB has no package file")
        if (zip.getEntry("META-INF/encryption.xml") != null && zip.getEntry("META-INF/rights.xml") != null)
            throw UnsupportedBookException("This EPUB is DRM-protected and can't be opened")
        val opf = xml(zip.text(opfPath) ?: throw UnsupportedBookException("EPUB package missing"))
        val base = opfPath.substringBeforeLast('/', "")

        val title = opf.getElementsByTag("dc:title").firstOrNull()?.text()
            ?: opf.getElementsByTag("title").firstOrNull()?.text()
        val author = (opf.getElementsByTag("dc:creator").firstOrNull() ?: opf.getElementsByTag("creator").firstOrNull())?.text()

        data class Item(val href: String, val type: String, val props: String, val overlay: String)
        val manifest = HashMap<String, Item>()
        opf.getElementsByTag("item").forEach {
            manifest[it.attr("id")] = Item(resolve(base, it.attr("href")), it.attr("media-type"), it.attr("properties"),
                it.attr("media-overlay"))
        }
        // where each spine document's text ended up: chapter index, first paragraph, parsed page
        class Placed(val item: Item, val chapter: Int, val paraBase: Int, val doc: Document)
        val placed = ArrayList<Placed>()

        // Table of contents titles: EPUB3 nav, then EPUB2 NCX
        val tocTitles = HashMap<String, String>()
        manifest.values.firstOrNull { it.props.contains("nav") }?.let { nav ->
            val navBase = nav.href.substringBeforeLast('/', "")
            zip.text(nav.href)?.let { html ->
                val d = Jsoup.parse(html)
                val tocNav = d.select("nav").firstOrNull { it.attr("epub:type") == "toc" } ?: d.selectFirst("nav")
                tocNav?.select("a[href]")?.forEach { a ->
                    val p = resolve(navBase, a.attr("href"))
                    if (!tocTitles.containsKey(p)) tocTitles[p] = TextUtil.clean(a.text())
                }
            }
        }
        if (tocTitles.isEmpty()) {
            val ncxId = opf.getElementsByTag("spine").firstOrNull()?.attr("toc")
            val ncx = ncxId?.let { manifest[it] } ?: manifest.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
            ncx?.let { n ->
                val ncxBase = n.href.substringBeforeLast('/', "")
                zip.text(n.href)?.let { x ->
                    xml(x).getElementsByTag("navPoint").forEach { np ->
                        val label = np.getElementsByTag("text").firstOrNull()?.text() ?: return@forEach
                        val src = np.getElementsByTag("content").firstOrNull()?.attr("src") ?: return@forEach
                        val p = resolve(ncxBase, src)
                        if (!tocTitles.containsKey(p)) tocTitles[p] = TextUtil.clean(label)
                    }
                }
            }
        }

        val chapters = ArrayList<Chapter>()
        val xps = ArrayList<List<String>>()
        var pendingTitle: String? = null
        opf.getElementsByTag("itemref").forEachIndexed { i, ref ->
            if (ref.attr("linear") == "no") return@forEachIndexed
            val item = manifest[ref.attr("idref")] ?: return@forEachIndexed
            if (!item.type.contains("html") && !item.type.contains("xml")) return@forEachIndexed
            val html = zip.text(item.href) ?: return@forEachIndexed
            val page = Jsoup.parse(html)
            val keep = if (item.overlay.isNotEmpty()) page.clone() else null
            val blocks = TextUtil.blocks(page.body())
            val frag = "/body/DocFragment[${i + 1}]/body"
            val blockXp = blocks.map { b -> TextUtil.xpath(b.node).let { if (it.isEmpty()) frag else "$frag/$it" } }
            val tocTitle = tocTitles[item.href]
            if (blocks.isEmpty()) { if (tocTitle != null) pendingTitle = tocTitle; return@forEachIndexed }
            val heading = blocks.firstOrNull { it.heading in 1..3 }?.text
            val t = tocTitle ?: pendingTitle ?: heading?.take(100) ?: "Section ${chapters.size + 1}"
            pendingTitle = null
            // fold tiny untitled fragments into the previous chapter
            if (tocTitle == null && heading == null && chapters.isNotEmpty() && blocks.size < 4) {
                val last = chapters.removeAt(chapters.size - 1)
                if (keep != null) placed.add(Placed(item, chapters.size, last.paragraphs.size, keep))
                chapters.add(Chapter(last.title, last.paragraphs + blocks.map { it.text }))
                xps.add(xps.removeAt(xps.size - 1) + blockXp)
            } else {
                if (keep != null) placed.add(Placed(item, chapters.size, 0, keep))
                chapters.add(Chapter(t, blocks.map { it.text }))
                xps.add(blockXp)
            }
        }

        // ---- EPUB 3 Media Overlays (read-along narration)
        val audio = ArrayList<String>()
        val clips = ArrayList<SyncMap.Clip>()
        for (pl in placed) {
            val smilItem = manifest[pl.item.overlay] ?: continue
            val smil = zip.text(smilItem.href)?.let { xml(it) } ?: continue
            val smilBase = smilItem.href.substringBeforeLast('/', "")
            val paras = chapters[pl.chapter].paragraphs
            var cp = pl.paraBase; var co = 0
            for (par in smil.getElementsByTag("par")) {
                val textSrc = par.getElementsByTag("text").firstOrNull()?.attr("src") ?: continue
                val au = par.getElementsByTag("audio").firstOrNull() ?: continue
                val frag = textSrc.substringAfter('#', "")
                val audioPath = resolve(smilBase, au.attr("src"))
                val begin = SyncMap.parseClock(au.attr("clipBegin").ifEmpty { au.attr("clip-begin") }) ?: 0L
                val end = SyncMap.parseClock(au.attr("clipEnd").ifEmpty { au.attr("clip-end") }) ?: (begin + 1)
                val target = if (frag.isEmpty()) null else pl.doc.getElementById(frag)
                val text = target?.let { TextUtil.clean(it.text()) }.orEmpty()
                // find this sentence in the text, moving forward from the previous one
                var found = false
                if (text.isNotEmpty()) {
                    val probes = listOf(text, text.take(40), text.take(16)).distinct()
                    search@ for (probe in probes) for (pi in cp until minOf(paras.size, cp + 8)) {
                        val from = if (pi == cp) co else 0
                        val at = paras[pi].indexOf(probe, from)
                        if (at >= 0) {
                            cp = pi; co = at
                            val e = minOf(paras[pi].length, at + text.length)
                            var ti = audio.indexOf(audioPath)
                            if (ti < 0) { audio.add(audioPath); ti = audio.size - 1 }
                            clips.add(SyncMap.Clip(ti, begin, end, pl.chapter, pi, at, e))
                            co = e
                            found = true
                            break@search
                        }
                    }
                }
                if (!found && cp < paras.size) {
                    // couldn't match the words exactly: keep the timing at the current spot
                    var ti = audio.indexOf(audioPath)
                    if (ti < 0) { audio.add(audioPath); ti = audio.size - 1 }
                    clips.add(SyncMap.Clip(ti, begin, end, pl.chapter, cp, co.coerceAtMost(paras[cp].length),
                        paras[cp].length))
                }
            }
        }
        val narration = if (clips.size >= 2 && audio.isNotEmpty()) Narration(audio, clips) else null

        // cover
        val coverItem = manifest.values.firstOrNull { it.props.contains("cover-image") }
            ?: opf.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")?.let { manifest[it] }
            ?: manifest.entries.firstOrNull { it.key.contains("cover", true) && it.value.type.startsWith("image") }?.value
            ?: manifest.values.firstOrNull { it.type.startsWith("image") && it.href.contains("cover", true) }
        val cover = coverItem?.let { zip.bytes(it.href) }
        Parsed(title, author, chapters, cover, narration = narration, xpointers = xps)
    }
}

// ============================================================================ PDF
object PdfParser {
    fun parse(context: Context, file: File): Parsed {
        PDFBoxResourceLoader.init(context.applicationContext)
        val doc = try { PDDocument.load(file) } catch (e: Exception) {
            throw UnsupportedBookException("This PDF can't be opened (it may be password protected)")
        }
        doc.use { d ->
            val n = d.numberOfPages
            val info = d.documentInformation
            val stripper = PDFTextStripper()
            stripper.setSortByPosition(true)
            val pages = (1..n).map { p ->
                stripper.setStartPage(p)
                stripper.setEndPage(p)
                runCatching { stripper.getText(d) }.getOrDefault("")
            }

            // Chapter starts from the outline (bookmarks), if any
            val starts = ArrayList<Pair<Int, String>>()
            runCatching {
                var item: PDOutlineItem? = d.documentCatalog.documentOutline?.firstChild
                while (item != null) {
                    val page = item.findDestinationPage(d)
                    if (page != null) {
                        val idx = d.pages.indexOf(page)
                        if (idx >= 0) starts.add(idx to (item.title ?: "Chapter"))
                    }
                    item = item.nextSibling
                }
            }
            val sorted = starts.distinctBy { it.first }.sortedBy { it.first }
            val chapters = ArrayList<Chapter>()
            if (sorted.size >= 2) {
                if (sorted.first().first > 0) chapters.add(Chapter("Front matter", paragraphs(pages.subList(0, sorted.first().first))))
                sorted.forEachIndexed { i, (start, title) ->
                    val end = if (i + 1 < sorted.size) sorted[i + 1].first else n
                    if (end > start) chapters.add(Chapter(title, paragraphs(pages.subList(start, end))))
                }
            } else {
                val per = 10
                for (s in 0 until n step per) {
                    val e = minOf(n, s + per)
                    chapters.add(Chapter("Pages ${s + 1}–$e", paragraphs(pages.subList(s, e))))
                }
            }
            val nonEmpty = chapters.filter { it.paragraphs.isNotEmpty() }
            if (nonEmpty.isEmpty()) throw UnsupportedBookException("This PDF has no readable text (it may be scanned images). Use page view to read it.")
            return Parsed(info?.title?.takeIf { it.isNotBlank() }, info?.author, nonEmpty, coverBitmap = renderFirstPage(file))
        }
    }

    /** Re-flows hard-wrapped PDF lines into paragraphs. */
    private fun paragraphs(pages: List<String>): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (page in pages) {
            val lines = page.replace("\r", "").split('\n')
            val maxLen = lines.maxOfOrNull { it.trim().length } ?: 0
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty()) { if (sb.isNotEmpty()) { out.add(TextUtil.clean(sb.toString())); sb.setLength(0) }; continue }
                if (line.matches(Regex("^\\d{1,4}$"))) continue // page numbers
                val shortLine = line.length < maxLen * 0.5 && line.last() !in ",;-"
                if (shortLine && sb.isNotEmpty() && line.first().isUpperCase()) { out.add(TextUtil.clean(sb.toString())); sb.setLength(0) }
                if (sb.endsWith("-") && line.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1)
                else if (sb.isNotEmpty()) sb.append(' ')
                sb.append(line)
                val endsSentence = line.last() in ".!?\"”’:"
                if ((endsSentence && line.length < maxLen * 0.75) || shortLine) { out.add(TextUtil.clean(sb.toString())); sb.setLength(0) }
            }
        }
        if (sb.isNotEmpty()) out.add(TextUtil.clean(sb.toString()))
        return out.filter { it.isNotBlank() }
    }

    fun renderFirstPage(file: File): Bitmap? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                r.openPage(0).use { p ->
                    val w = 600
                    val h = (w.toFloat() * p.height / p.width).toInt()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }.getOrNull()
}

// ============================================================================ MOBI / AZW / AZW3 / PRC
object MobiParser {
    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, o: Int) = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
        ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    fun parse(file: File): Parsed {
        val data = file.readBytes()
        if (data.size < 78) throw UnsupportedBookException("File is too small to be a Kindle book")
        val numRecords = u16(data, 76)
        val offsets = IntArray(numRecords) { u32(data, 78 + it * 8).toInt() }
        fun record(i: Int): ByteArray {
            val start = offsets[i]
            val end = if (i + 1 < numRecords) offsets[i + 1] else data.size
            return data.copyOfRange(start, end)
        }
        val r0 = record(0)
        val compression = u16(r0, 0)
        val textRecords = u16(r0, 8)
        val encryption = u16(r0, 12)
        if (encryption != 0) throw UnsupportedBookException("This Kindle book is DRM-protected and can't be opened")
        if (compression == 17480) throw UnsupportedBookException("This Kindle book uses HUFF/CDIC compression, which isn't supported. Convert it to EPUB with Calibre.")

        var title: String? = null
        var author: String? = null
        var cover: ByteArray? = null
        var encoding = "windows-1252"
        var extraFlags = 0
        val isMobi = r0.size > 20 && String(r0, 16, 4, Charsets.US_ASCII) == "MOBI"
        if (isMobi) {
            val headerLen = u32(r0, 20).toInt()
            if (u32(r0, 28) == 65001L) encoding = "UTF-8"
            val nameOff = u32(r0, 84).toInt(); val nameLen = u32(r0, 88).toInt()
            if (nameOff > 0 && nameOff + nameLen <= r0.size) title = String(r0, nameOff, nameLen, charset(encoding))
            if (headerLen >= 0xE4 && r0.size > 0xF4) extraFlags = u16(r0, 0xF2)
            val firstImage = u32(r0, 108).toInt()
            val exthFlags = u32(r0, 128)
            if ((exthFlags and 0x40L) != 0L) runCatching {
                var p = 16 + headerLen
                if (String(r0, p, 4, Charsets.US_ASCII) == "EXTH") {
                    val count = u32(r0, p + 8).toInt()
                    p += 12
                    repeat(count) {
                        val type = u32(r0, p).toInt(); val len = u32(r0, p + 4).toInt()
                        val v = r0.copyOfRange(p + 8, p + len)
                        when (type) {
                            100 -> if (author == null) author = String(v, charset(encoding))
                            503 -> title = String(v, charset(encoding))
                            201 -> if (firstImage in 1 until numRecords) {
                                val idx = firstImage + u32(v, 0).toInt()
                                if (idx < numRecords) cover = record(idx)
                            }
                        }
                        p += len
                    }
                }
            }
        }

        val out = java.io.ByteArrayOutputStream()
        for (i in 1..minOf(textRecords, numRecords - 1)) {
            var rec = record(i)
            val trail = trailingSize(rec, extraFlags)
            if (trail in 1 until rec.size) rec = rec.copyOfRange(0, rec.size - trail)
            out.write(if (compression == 2) palmDoc(rec) else rec)
        }
        val html = String(out.toByteArray(), charset(encoding))
        val parts = html.split(Regex("<mbp:pagebreak[^>]*>", RegexOption.IGNORE_CASE))
        val chapters = ArrayList<Chapter>()
        if (parts.size > 1) {
            parts.forEach { part ->
                val blocks = TextUtil.blocks(Jsoup.parse(part).body())
                if (blocks.isEmpty()) return@forEach
                val t = blocks.firstOrNull { it.heading > 0 }?.text ?: blocks.first().text.takeIf { it.length < 70 }
                chapters.add(Chapter((t ?: "Section ${chapters.size + 1}").take(100), blocks.map { it.text }))
            }
        } else {
            chapters.addAll(TextUtil.chaptersFromBlocks(TextUtil.blocks(Jsoup.parse(html).body()), title ?: "Book"))
        }
        if (chapters.isEmpty()) throw UnsupportedBookException("No readable text found in this Kindle book")
        return Parsed(title, author, chapters, cover)
    }

    private fun trailingSize(rec: ByteArray, flags: Int): Int {
        var num = 0
        var f = flags shr 1
        while (f != 0) {
            if ((f and 1) != 0) {
                var end = rec.size - num
                var bitpos = 0; var result = 0
                while (end > 0) {
                    val v = rec[end - 1].toInt() and 0xFF
                    result = result or ((v and 0x7F) shl bitpos)
                    bitpos += 7; end--
                    if ((v and 0x80) != 0 || bitpos >= 28) break
                }
                num += result
            }
            f = f shr 1
        }
        if ((flags and 1) != 0) {
            val idx = rec.size - num - 1
            if (idx >= 0) num += (rec[idx].toInt() and 0x3) + 1
        }
        return num
    }

    private fun palmDoc(src: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(src.size * 2)
        val buf = ByteArray(src.size * 9)
        var o = 0
        var i = 0
        while (i < src.size) {
            val c = src[i++].toInt() and 0xFF
            when {
                c == 0 || c in 0x09..0x7F -> buf[o++] = c.toByte()
                c in 1..8 -> { for (k in 0 until c) if (i < src.size) buf[o++] = src[i++] }
                c in 0x80..0xBF -> {
                    if (i >= src.size) break
                    val pair = (c shl 8) or (src[i++].toInt() and 0xFF)
                    val dist = (pair and 0x3FFF) shr 3
                    val len = (pair and 7) + 3
                    for (k in 0 until len) { if (o - dist >= 0) { buf[o] = buf[o - dist]; o++ } }
                }
                else -> { buf[o++] = ' '.code.toByte(); buf[o++] = (c xor 0x80).toByte() }
            }
        }
        out.write(buf, 0, o)
        return out.toByteArray()
    }
}

// ============================================================================ FB2
object Fb2Parser {
    fun parse(file: File): Parsed {
        val bytes = if (file.name.endsWith(".zip", true)) ZipFile(file).use { z ->
            val e = z.entries().asSequence().firstOrNull { it.name.endsWith(".fb2", true) }
                ?: throw UnsupportedBookException("No .fb2 inside the zip")
            z.getInputStream(e).use { it.readBytes() }
        } else file.readBytes()
        val head = String(bytes, 0, minOf(200, bytes.size), Charsets.ISO_8859_1)
        val enc = Regex("encoding=\"([^\"]+)\"").find(head)?.groupValues?.get(1)
        val text = runCatching { if (enc != null) String(bytes, charset(enc)) else TextUtil.decode(bytes) }.getOrElse { TextUtil.decode(bytes) }
        val d = xml(text)
        val ti = d.getElementsByTag("title-info").firstOrNull()
        val title = ti?.getElementsByTag("book-title")?.firstOrNull()?.text()
        val author = ti?.getElementsByTag("author")?.firstOrNull()?.let {
            listOf("first-name", "middle-name", "last-name").mapNotNull { n -> it.getElementsByTag(n).firstOrNull()?.text() }.joinToString(" ")
        }
        val body = d.getElementsByTag("body").firstOrNull { !it.hasAttr("name") } ?: d.getElementsByTag("body").firstOrNull()
            ?: throw UnsupportedBookException("FB2 has no body")
        val sections = body.children().filter { it.tagName() == "section" }
        fun paras(el: org.jsoup.nodes.Element) = el.allElements
            .filter { it.tagName() in setOf("p", "subtitle", "v", "text-author") }
            .map { TextUtil.clean(it.text()) }.filter { it.isNotEmpty() }
        val chapters = if (sections.isEmpty()) listOf(Chapter(title ?: "Book", paras(body))) else sections.mapIndexed { i, s ->
            val t = s.children().firstOrNull { it.tagName() == "title" }?.text()?.let { TextUtil.clean(it) }
            Chapter(t?.takeIf { it.isNotBlank() } ?: "Chapter ${i + 1}", paras(s))
        }.filter { it.paragraphs.isNotEmpty() }
        val coverId = ti?.getElementsByTag("coverpage")?.firstOrNull()?.getElementsByTag("image")?.firstOrNull()
            ?.let { img -> img.attributes().firstOrNull { it.key.endsWith("href") }?.value?.removePrefix("#") }
        val cover = coverId?.let { id ->
            d.getElementsByTag("binary").firstOrNull { it.attr("id") == id }?.let {
                runCatching { Base64.decode(it.text(), Base64.DEFAULT) }.getOrNull()
            }
        }
        return Parsed(title, author, chapters, cover)
    }
}

// ============================================================================ TXT / MD / RTF
object PlainParser {
    private val chapterLine = Regex(
        """^\s*((chapter|part|book|prologue|epilogue|preface|introduction|act|section)\b.{0,60}|[IVXLC]{1,7}\.?|\d{1,3}\.)\s*$""",
        RegexOption.IGNORE_CASE,
    )

    fun parseTxt(file: File): Parsed = Parsed(null, null, fromText(TextUtil.decode(file.readBytes()), file.nameWithoutExtension))

    fun fromText(text: String, fallback: String): List<Chapter> {
        val norm = text.replace("\r\n", "\n").replace('\r', '\n')
        val paras: List<String> = if (Regex("\n\\s*\n").containsMatchIn(norm)) {
            norm.split(Regex("\n\\s*\n")).map { TextUtil.clean(it) }.filter { it.isNotEmpty() }
        } else norm.split('\n').map { TextUtil.clean(it) }.filter { it.isNotEmpty() }
        val chapters = ArrayList<Chapter>()
        var title = fallback
        var cur = ArrayList<String>()
        for (p in paras) {
            if (p.length < 70 && chapterLine.matches(p)) {
                if (cur.isNotEmpty()) chapters.add(Chapter(title, cur))
                title = p; cur = arrayListOf(p)
            } else cur.add(p)
        }
        if (cur.isNotEmpty()) chapters.add(Chapter(title, cur))
        return if (chapters.size <= 1) TextUtil.chunk(paras, fallback) else chapters
    }

    fun parseMarkdown(file: File): Parsed {
        val lines = TextUtil.decode(file.readBytes()).replace("\r", "").split('\n')
        val blocks = ArrayList<Block>()
        val sb = StringBuilder()
        fun flush() { val t = TextUtil.clean(sb.toString()); if (t.isNotEmpty()) blocks.add(Block(t)); sb.setLength(0) }
        for (raw in lines) {
            val h = Regex("^(#{1,6})\\s+(.*)").find(raw)
            when {
                h != null -> { flush(); blocks.add(Block(stripMd(h.groupValues[2]), h.groupValues[1].length)) }
                raw.isBlank() -> flush()
                raw.trimStart().startsWith("```") -> flush()
                else -> sb.append(stripMd(raw.replace(Regex("^\\s*([-*+]|\\d+\\.)\\s+"), "").removePrefix(">"))).append(' ')
            }
        }
        flush()
        return Parsed(blocks.firstOrNull { it.heading == 1 }?.text, null, TextUtil.chaptersFromBlocks(blocks, file.nameWithoutExtension))
    }

    private fun stripMd(s: String) = s
        .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
        .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("[*_`~]{1,3}"), "")

    fun parseRtf(file: File): Parsed {
        val s = String(file.readBytes(), Charsets.ISO_8859_1)
        val out = StringBuilder()
        var i = 0
        var depth = 0
        var skipDepth = -1
        var ucSkip = 1
        val skipDest = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "listtable", "listoverridetable", "themedata", "datastore", "xmlnstbl", "generator", "rsidtbl")
        while (i < s.length) {
            val c = s[i]
            when (c) {
                '{' -> { depth++; i++ }
                '}' -> { if (depth == skipDepth) skipDepth = -1; depth--; i++ }
                '\\' -> {
                    i++
                    if (i >= s.length) break
                    val n = s[i]
                    when {
                        n == '\\' || n == '{' || n == '}' -> { if (skipDepth < 0) out.append(n); i++ }
                        n == '*' -> { if (skipDepth < 0) skipDepth = depth; i++ }
                        n == '\'' -> {
                            val hex = s.substring(i + 1, minOf(i + 3, s.length))
                            if (skipDepth < 0) hex.toIntOrNull(16)?.let { out.append(String(byteArrayOf(it.toByte()), charset("windows-1252"))) }
                            i += 3
                        }
                        n.isLetter() -> {
                            val start = i
                            while (i < s.length && s[i].isLetter()) i++
                            val word = s.substring(start, i)
                            val numStart = i
                            if (i < s.length && (s[i] == '-' || s[i].isDigit())) { i++; while (i < s.length && s[i].isDigit()) i++ }
                            val num = s.substring(numStart, i).toIntOrNull()
                            if (i < s.length && s[i] == ' ') i++
                            if (skipDepth >= 0) continue
                            when (word) {
                                in skipDest -> skipDepth = depth
                                "par", "line", "sect", "page" -> out.append('\n')
                                "tab" -> out.append(' ')
                                "uc" -> ucSkip = num ?: 1
                                "u" -> if (num != null) { out.append((if (num < 0) num + 65536 else num).toChar()); i += ucSkip }
                                "emdash" -> out.append('—')
                                "endash" -> out.append('–')
                                "lquote" -> out.append('‘')
                                "rquote" -> out.append('’')
                                "ldblquote" -> out.append('“')
                                "rdblquote" -> out.append('”')
                            }
                        }
                        else -> i++
                    }
                }
                '\r', '\n' -> i++
                else -> { if (skipDepth < 0) out.append(c); i++ }
            }
        }
        return Parsed(null, null, fromText(out.toString().replace("\n", "\n\n"), file.nameWithoutExtension))
    }
}

// ============================================================================ HTML / DOCX / ODT
object DocParser {
    fun parseHtml(file: File): Parsed {
        val d = Jsoup.parse(TextUtil.decode(file.readBytes()))
        val title = d.title().takeIf { it.isNotBlank() }
        val author = d.selectFirst("meta[name=author]")?.attr("content")
        return Parsed(title, author, TextUtil.chaptersFromBlocks(TextUtil.blocks(d.body()), title ?: file.nameWithoutExtension))
    }

    fun parseDocx(file: File): Parsed = ZipFile(file).use { z ->
        val doc = xml(z.text("word/document.xml") ?: throw UnsupportedBookException("Not a valid Word document"))
        val core = z.text("docProps/core.xml")?.let { xml(it) }
        val blocks = ArrayList<Block>()
        doc.getElementsByTag("w:p").forEach { p ->
            val sb = StringBuilder()
            p.allElements.forEach { e ->
                when (e.tagName()) {
                    "w:t" -> sb.append(e.wholeText())
                    "w:tab" -> sb.append(' ')
                    "w:br", "w:cr" -> sb.append(' ')
                }
            }
            val t = TextUtil.clean(sb.toString())
            if (t.isEmpty()) return@forEach
            val style = p.getElementsByTag("w:pStyle").firstOrNull()?.attr("w:val") ?: ""
            val level = when {
                style.equals("Title", true) -> 1
                style.startsWith("Heading", true) -> style.filter { it.isDigit() }.toIntOrNull() ?: 1
                else -> 0
            }
            blocks.add(Block(t, level))
        }
        val title = core?.getElementsByTag("dc:title")?.firstOrNull()?.text()?.takeIf { it.isNotBlank() }
        val author = core?.getElementsByTag("dc:creator")?.firstOrNull()?.text()
        Parsed(title, author, TextUtil.chaptersFromBlocks(blocks, title ?: file.nameWithoutExtension))
    }

    fun parseOdt(file: File): Parsed = ZipFile(file).use { z ->
        val doc = xml(z.text("content.xml") ?: throw UnsupportedBookException("Not a valid OpenDocument file"))
        val meta = z.text("meta.xml")?.let { xml(it) }
        val blocks = ArrayList<Block>()
        doc.allElements.forEach { e ->
            when (e.tagName()) {
                "text:h" -> TextUtil.clean(e.text()).takeIf { it.isNotEmpty() }?.let {
                    blocks.add(Block(it, e.attr("text:outline-level").toIntOrNull() ?: 1))
                }
                "text:p" -> if (e.parents().none { it.tagName() == "text:p" })
                    TextUtil.clean(e.text()).takeIf { it.isNotEmpty() }?.let { blocks.add(Block(it)) }
            }
        }
        val title = meta?.getElementsByTag("dc:title")?.firstOrNull()?.text()
        Parsed(title, meta?.getElementsByTag("meta:initial-creator")?.firstOrNull()?.text(),
            TextUtil.chaptersFromBlocks(blocks, title ?: file.nameWithoutExtension))
    }
}
