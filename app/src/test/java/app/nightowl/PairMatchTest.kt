package app.nightowl

import app.nightowl.core.model.BookContent
import app.nightowl.core.model.Chapter
import app.nightowl.core.model.Position
import app.nightowl.pair.Anchor
import app.nightowl.pair.Heard
import app.nightowl.pair.PairSync
import app.nightowl.pair.TextIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PairMatchTest {
    private val vocab = ("night owl river stone lantern whisper forest morning cold bright quiet garden window letter " +
        "silver horse dream market winter candle bridge shadow mountain story voice harbor island anchor feather").split(" ")

    private fun book(): BookContent {
        val r = Random(7)
        val chapters = (0 until 5).map { c ->
            Chapter("Chapter ${c + 1}", (0 until 40).map {
                (0 until 25).joinToString(" ") { vocab[r.nextInt(vocab.size)] }.replaceFirstChar { it.uppercase() } + "."
            })
        }
        return BookContent(chapters)
    }

    @Test fun findsSnippetDespiteMishearing() {
        val idx = TextIndex(book())
        val start = 2_345
        val heard = (0 until 40).map { j ->
            val w = if (j == 7 || j == 19) "uh" else idx.words[start + j]
            Heard(w, 600_000L + j * 400)
        }
        val a = idx.locate(heard, expected = 2_000)
        assertNotNull(a)
        assertTrue("got ${a!!.word}", kotlin.math.abs(a.word - start) <= 3)
        assertEquals(600_000L, a.ms)
        val p = idx.positionOf(a.word)
        assertEquals(a.word, idx.wordAt(p))
    }

    @Test fun rejectsUnrelatedSpeech() {
        val idx = TextIndex(book())
        val heard = "this is audible hope you have enjoyed this program produced by someone".split(" ").mapIndexed { i, w -> Heard(w, i * 400L) }
        assertNull(idx.locate(heard))
    }

    @Test fun estimatesUseAnchors() {
        val anchors = listOf(Anchor(1000, 400_000), Anchor(2000, 800_000))
        assertEquals(600_000L, TextIndex.estimateMs(1500, 5000, 2_000_000, anchors))
        assertEquals(1500, TextIndex.estimateWord(600_000, 5000, 2_000_000, anchors))
        assertEquals(Position(), TextIndex(BookContent(emptyList())).positionOf(0))
    }

    @Test fun titleSimilarity() {
        assertTrue(PairSync.similarity("The Hobbit J.R.R. Tolkien", "The Hobbit (Unabridged) Tolkien") > 0.5)
        assertTrue(PairSync.similarity("The Hobbit", "Dune") < 0.1)
    }

    @Test fun readAlongWindowGivesManyAnchors() {
        val idx = TextIndex(book())
        val start = 3_000
        val heard = (0 until 35).map { j -> Heard(if (j == 10) "um" else idx.words[start + j], 120_000L + j * 380) }
        val got = app.nightowl.pair.ReadAlong.alignWindow(idx, heard, 2_900)
        assertTrue("anchors ${got.size}", got.size >= 25)
        assertTrue(got.all { kotlin.math.abs(it.word - (start + ((it.ms - 120_000L) / 380).toInt())) <= 1 })
    }

    @Test fun strayAnchorsDropped() {
        val a = listOf(Anchor(10, 1000), Anchor(5000, 1500), Anchor(20, 2000), Anchor(30, 3000), Anchor(40, 4000))
        val m = app.nightowl.pair.ReadAlong.monotonic(a)
        assertEquals(listOf(10, 20, 30, 40), m.map { it.word })
    }
}
