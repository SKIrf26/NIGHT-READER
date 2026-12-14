package app.nightowl.importer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.nightowl.core.model.Chapter
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A block of text with an optional heading level (1..6, 0 = body text). */
data class Block(val text: String, val heading: Int = 0, val node: Element? = null)

object TextUtil {
    private val ws = Regex("[\\s\\u00A0\\u200B]+")
    private val blockTags = setOf(
        "p", "div", "section", "article", "aside", "header", "footer", "blockquote", "pre", "li", "ul", "ol",
        "dl", "dt", "dd", "table", "tr", "td", "th", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "figure",
        "figcaption", "body", "main", "nav", "address", "center",
    )

    fun clean(s: String): String = ws.replace(s, " ").trim()

    /** Flattens HTML into paragraphs, remembering headings. */
    fun blocks(root: Element): List<Block> {
        root.select("script, style, head, noscript, svg, math").remove()
        val out = ArrayList<Block>()
        val sb = StringBuilder()
        var level = 0
        val open = ArrayList<Element>()
        fun flush() {
            val t = clean(sb.toString())
            if (t.isNotEmpty()) out.add(Block(t, level, open.lastOrNull()))
            sb.setLength(0)
            level = 0
        }
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> sb.append(node.wholeText)
                    is Element -> {
                        val n = node.normalName()
                        when {
                            n == "br" -> sb.append(' ')
                            n in blockTags -> {
                                flush()
                                open.add(node)
                                if (n.length == 2 && n[0] == 'h' && n[1].isDigit()) level = n[1].digitToInt()
                            }
                            n == "img" -> {
                                val alt = node.attr("alt")
                                if (alt.isNotBlank() && alt.length < 60 && !alt.contains("cover", true)) sb.append(' ')
                            }
                        }
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.normalName() in blockTags) {
                    val n = node.normalName()
                    val keep = if (n.length == 2 && n[0] == 'h' && n[1].isDigit()) n[1].digitToInt() else level
                    level = keep
                    flush()
                    if (open.isNotEmpty() && open.last() === node) open.removeAt(open.size - 1)
                }
            }
        }, root)
        flush()
        return out
    }

    /** KOReader-style path of an element below <body>, e.g. "div/p[3]" (index only when siblings share the name). */
    fun xpath(el: Element?): String {
        val parts = ArrayList<String>()
        var e: Element? = el
        while (e != null && e.normalName() != "body" && e.normalName() != "#root") {
            val parent = e.parent()
            val name = e.normalName()
            val same = parent?.children()?.filter { it.normalName() == name } ?: listOf(e)
            parts.add(if (same.size > 1) "$name[${same.indexOf(e) + 1}]" else name)
            e = parent
        }
        return parts.asReversed().joinToString("/")
    }

    /** Splits blocks into chapters at h1/h2 (or h3 if no larger headings exist). */
    fun chaptersFromBlocks(blocks: List<Block>, fallbackTitle: String): List<Chapter> {
        if (blocks.isEmpty()) return emptyList()
        val topLevel = (1..3).firstOrNull { l -> blocks.count { it.heading == l } >= 2 } ?: 0
        if (topLevel == 0) return chunk(blocks.map { it.text }, fallbackTitle)
        val out = ArrayList<Chapter>()
        var title = fallbackTitle
        var paras = ArrayList<String>()
        for (b in blocks) {
            if (b.heading in 1..topLevel) {
                if (paras.isNotEmpty()) out.add(Chapter(title, paras))
                title = b.text.take(120)
                paras = arrayListOf(b.text)
            } else paras.add(b.text)
        }
        if (paras.isNotEmpty()) out.add(Chapter(title, paras))
        return out
    }

    /** Splits a long list of paragraphs into roughly even parts. */
    fun chunk(paras: List<String>, title: String, size: Int = 80): List<Chapter> {
        if (paras.size <= size * 1.5) return listOf(Chapter(title, paras))
        return paras.chunked(size).mapIndexed { i, p -> Chapter("Part ${i + 1}", p) }
    }

    fun decode(bytes: ByteArray): String {
        var b = bytes
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) b = b.copyOfRange(3, b.size)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b)).toString()
        } catch (e: CharacterCodingException) {
            String(b, Charset.forName("windows-1252"))
        }
    }

    fun naturalCompare(a: String, b: String): Int {
        val ra = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList()
        val rb = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ra.size, rb.size)) {
            val x = ra[i]; val y = rb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                val bx = x.trimStart('0').ifEmpty { "0" }; val by = y.trimStart('0').ifEmpty { "0" }
                if (bx.length != by.length) bx.length - by.length else bx.compareTo(by)
            } else x.compareTo(y)
            if (c != 0) return c
        }
        return ra.size - rb.size
    }

    val naturalOrder = Comparator<String> { a, b -> naturalCompare(a, b) }

    /** Saves a scaled JPEG cover. Returns the path or null. */
    fun saveCover(bytes: ByteArray?, dir: File): String? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outHeight / sample > 1200) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            saveBitmap(bmp, dir)
        }.getOrNull()
    }

    fun saveBitmap(bmp: Bitmap, dir: File): String {
        val f = File(dir, "cover.jpg")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return f.absolutePath
    }
}
