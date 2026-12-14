package app.nightowl.pair

import app.nightowl.core.model.BookContent
import app.nightowl.core.model.Position
import java.text.Normalizer

/** One word recognised in the audiobook, [ms] from the start of the whole book. */
data class Heard(val word: String, val ms: Long)

/** A confirmed link between a word of the ebook and a moment of the audiobook. */
data class Anchor(val word: Int, val ms: Long)

/**
 * Every word of an ebook, in order, with an index of 3-word sequences so a few seconds of
 * recognised speech can be located anywhere in the book.
 */
class TextIndex(content: BookContent) {
    val words: Array<String>
    private val chapter: IntArray
    private val paragraph: IntArray
    private val offset: IntArray
    private val tri = HashMap<Long, IntArray>()

    init {
        val w = ArrayList<String>(100_000)
        val ch = ArrayList<Int>(); val pa = ArrayList<Int>(); val of = ArrayList<Int>()
        content.chapters.forEachIndexed { ci, c ->
            c.paragraphs.forEachIndexed { pi, p ->
                wordRegex.findAll(p).forEach { m ->
                    val n = norm(m.value)
                    if (n.isNotEmpty()) { w.add(n); ch.add(ci); pa.add(pi); of.add(m.range.first) }
                }
            }
        }
        words = w.toTypedArray()
        chapter = ch.toIntArray(); paragraph = pa.toIntArray(); offset = of.toIntArray()
        val tmp = HashMap<Long, MutableList<Int>>()
        for (i in 0 until words.size - 2) tmp.getOrPut(key(words[i], words[i + 1], words[i + 2])) { ArrayList(1) }.add(i)
        tmp.forEach { (k, v) -> if (v.size <= 40) tri[k] = v.toIntArray() } // very common phrases tell us nothing
    }

    val size get() = words.size

    fun positionOf(word: Int): Position {
        if (words.isEmpty()) return Position()
        val i = word.coerceIn(0, words.size - 1)
        return Position(chapter[i], paragraph[i], offset[i])
    }

    /** Index of the first word at or after a reading position. */
    fun wordAt(pos: Position): Int {
        var lo = 0; var hi = words.size - 1; var ans = 0
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            val le = chapter[m] < pos.chapter || (chapter[m] == pos.chapter && (paragraph[m] < pos.paragraph ||
                (paragraph[m] == pos.paragraph && offset[m] <= pos.charOffset)))
            if (le) { ans = m; lo = m + 1 } else hi = m - 1
        }
        return ans
    }

    /**
     * Where in the book was [heard] spoken? Returns an anchor tying a text word to an audio time,
     * or null when the snippet doesn't match the text well enough (music, credits, a different edition).
     * [expected] (a word index) breaks ties between repeated passages.
     */
    fun locate(heard: List<Heard>, expected: Int? = null): Anchor? {
        val h = heard.map { it.copy(word = norm(it.word)) }.filter { it.word.isNotEmpty() }
        if (h.size < 5) return null
        // vote for "text index minus heard index"; small drifts (skipped/misheard words) share a bucket
        val votes = HashMap<Int, IntArray>() // bucket -> [count, firstHeardIdx, textIdx]
        for (j in 0 until h.size - 2) {
            val hits = tri[key(h[j].word, h[j + 1].word, h[j + 2].word)] ?: continue
            for (i in hits) {
                val b = (i - j) shr 2
                val v = votes.getOrPut(b) { intArrayOf(0, j, i) }
                v[0]++
                if (j < v[1]) { v[1] = j; v[2] = i }
            }
        }
        if (votes.isEmpty()) return null
        // merge neighbouring buckets, then score (votes, with a gentle pull toward where we expect to be)
        var best: IntArray? = null; var bestScore = Double.NEGATIVE_INFINITY
        for ((b, v) in votes) {
            val count = v[0] + (votes[b - 1]?.get(0) ?: 0) / 2 + (votes[b + 1]?.get(0) ?: 0) / 2
            if (count < 2) continue
            val dist = if (expected == null) 0.0 else kotlin.math.abs(v[2] - expected).toDouble() / words.size.coerceAtLeast(1)
            val score = count - dist * 4
            if (score > bestScore) { bestScore = score; best = v }
        }
        val v = best ?: return null
        return Anchor(v[2], h[v[1]].ms)
    }

    companion object {
        private val wordRegex = Regex("[\\p{L}\\p{N}'’]+")

        fun norm(s: String): String {
            val d = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            val sb = StringBuilder(d.length)
            for (c in d) if (c.isLetterOrDigit()) sb.append(c)
            return numberWords[sb.toString()] ?: sb.toString()
        }

        // speech recognisers write numbers as words
        private val numberWords = mapOf(
            "0" to "zero", "1" to "one", "2" to "two", "3" to "three", "4" to "four", "5" to "five",
            "6" to "six", "7" to "seven", "8" to "eight", "9" to "nine", "10" to "ten",
        )

        private fun key(a: String, b: String, c: String): Long {
            var x = 1125899906842597L
            for (s in arrayOf(a, b, c)) { for (ch in s) x = 31 * x + ch.code; x = 31 * x + 7 }
            return x
        }

        /** Audio time for a word, interpolated between known anchors (or by proportion when there are none). */
        fun estimateMs(word: Int, totalWords: Int, totalMs: Long, anchors: List<Anchor>): Long {
            val a = anchors.sortedBy { it.word }
            val before = a.lastOrNull { it.word <= word }
            val after = a.firstOrNull { it.word > word }
            val rate = when {
                before != null && after != null && after.word > before.word ->
                    (after.ms - before.ms).toDouble() / (after.word - before.word)
                totalWords > 0 && totalMs > 0 -> totalMs.toDouble() / totalWords
                else -> 400.0
            }.coerceIn(200.0, 800.0)
            val base = before ?: after
            val ms = if (base == null) (word * rate) else base.ms + (word - base.word) * rate
            return ms.toLong().coerceIn(0L, if (totalMs > 0) totalMs - 1000 else Long.MAX_VALUE)
        }

        /** Text word for an audio time, the reverse of [estimateMs]. */
        fun estimateWord(ms: Long, totalWords: Int, totalMs: Long, anchors: List<Anchor>): Int {
            val a = anchors.sortedBy { it.ms }
            val before = a.lastOrNull { it.ms <= ms }
            val after = a.firstOrNull { it.ms > ms }
            val rate = when {
                before != null && after != null && after.ms > before.ms -> (after.word - before.word).toDouble() / (after.ms - before.ms)
                totalMs > 0 -> totalWords.toDouble() / totalMs
                else -> 1 / 400.0
            }
            val base = before ?: after
            val w = if (base == null) ms * rate else base.word + (ms - base.ms) * rate
            return w.toInt().coerceIn(0, (totalWords - 1).coerceAtLeast(0))
        }
    }
}
