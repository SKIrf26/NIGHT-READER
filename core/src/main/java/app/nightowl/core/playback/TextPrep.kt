package app.nightowl.core.playback

import app.nightowl.core.data.Settings
import app.nightowl.core.model.Chapter
import java.text.BreakIterator
import java.util.Locale

/** A sentence-sized piece of a chapter that is sent to the TTS engine. */
data class Segment(val paragraph: Int, val start: Int, val end: Int, val charsBefore: Int)

object TextPrep {
    private const val MAX_SEG = 380

    /**
     * Splits a chapter into pieces for the voice. With [merge] > 0, neighbouring sentences in the
     * same paragraph are joined up to that many characters, so the engine pauses less often.
     */
    fun segment(chapter: Chapter, locale: Locale = Locale.getDefault(), merge: Int = 0): List<Segment> {
        val raw = sentences(chapter, locale)
        if (merge <= 0 || raw.isEmpty()) return raw
        val out = ArrayList<Segment>(raw.size)
        var cur = raw[0]
        for (i in 1 until raw.size) {
            val s = raw[i]
            if (s.paragraph == cur.paragraph && s.end - cur.start <= merge) cur = cur.copy(end = s.end)
            else { out.add(cur); cur = s }
        }
        out.add(cur)
        return out
    }

    private fun sentences(chapter: Chapter, locale: Locale): List<Segment> {
        val out = ArrayList<Segment>()
        var before = 0
        val it = BreakIterator.getSentenceInstance(locale)
        chapter.paragraphs.forEachIndexed { pi, p ->
            if (p.isBlank()) { before += p.length + 1; return@forEachIndexed }
            it.setText(p)
            var s = it.first()
            var e = it.next()
            while (e != BreakIterator.DONE) {
                splitLong(p, s, e).forEach { (a, b) ->
                    if (p.substring(a, b).isNotBlank()) out.add(Segment(pi, a, b, before + a))
                }
                s = e; e = it.next()
            }
            before += p.length + 1
        }
        return out
    }

    /** Break very long sentences at commas / semicolons / spaces so highlighting stays tight. */
    private fun splitLong(p: String, start: Int, end: Int): List<Pair<Int, Int>> {
        if (end - start <= MAX_SEG) return listOf(start to end)
        val res = ArrayList<Pair<Int, Int>>()
        var a = start
        while (end - a > MAX_SEG) {
            val window = p.substring(a, a + MAX_SEG)
            var cut = maxOf(window.lastIndexOf(", "), window.lastIndexOf("; "), window.lastIndexOf(": "))
            if (cut < MAX_SEG / 3) cut = window.lastIndexOf(' ')
            if (cut < MAX_SEG / 3) cut = MAX_SEG - 1
            res.add(a to a + cut + 1)
            a += cut + 1
        }
        res.add(a to end)
        return res
    }

    private val footnote = Regex("""\[\d{1,3}]|(?<=[a-z.,;])\d{1,3}(?=\s|$)""")
    private val url = Regex("""https?://\S+|www\.\S+""")
    private val repeatedPunct = Regex("""([*_=~#\-])\1{2,}""")

    /** Clean up a piece of text before speaking it. */
    fun prepare(text: String, s: Settings): String {
        var t = text
        if (s.skipFootnotes) t = footnote.replace(t, "")
        if (s.skipUrls) t = url.replace(t, "link")
        t = repeatedPunct.replace(t, " ")
        for (r in s.rules) {
            if (r.find.isBlank()) continue
            val pattern = if (r.wholeWord) "\\b" + Regex.escape(r.find) + "\\b" else Regex.escape(r.find)
            t = Regex(pattern, RegexOption.IGNORE_CASE).replace(t, Regex.escapeReplacement(r.replace))
        }
        return t
    }
}
