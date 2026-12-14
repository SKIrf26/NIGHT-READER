package app.nightowl

import app.nightowl.core.model.SyncMap
import app.nightowl.core.sync.KoHash
import app.nightowl.importer.EpubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NarrationTest {
    private fun narratedEpub(): File {
        val f = File.createTempFile("narr", ".epub")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, body: String) { z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<package><metadata><dc:title>Read Along</dc:title></metadata><manifest>
                <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml" media-overlay="s1"/>
                <item id="s1" href="smil/c1.smil" media-type="application/smil+xml"/>
                <item id="a1" href="audio/c1.mp3" media-type="audio/mpeg"/>
                </manifest><spine><itemref idref="c1"/></spine></package>""")
            put("OEBPS/text/c1.xhtml", """<html><body><h1 id="h">Chapter One</h1>
                <p><span id="s0">It was a dark night.</span> <span id="s1">The owl woke up.</span></p>
                <p><span id="s2">Then it flew   away.</span></p></body></html>""")
            put("OEBPS/smil/c1.smil", """<smil><body><seq>
                <par><text src="../text/c1.xhtml#h"/><audio src="../audio/c1.mp3" clipBegin="0s" clipEnd="1.5s"/></par>
                <par><text src="../text/c1.xhtml#s0"/><audio src="../audio/c1.mp3" clipBegin="0:00:01.500" clipEnd="0:00:03.000"/></par>
                <par><text src="../text/c1.xhtml#s1"/><audio src="../audio/c1.mp3" clipBegin="3000ms" clipEnd="4.2"/></par>
                <par><text src="../text/c1.xhtml#s2"/><audio src="../audio/c1.mp3" clipBegin="00:04.200" clipEnd="00:06.000"/></par>
                </seq></body></smil>""")
            z.putNextEntry(ZipEntry("OEBPS/audio/c1.mp3")); z.write(ByteArray(10)); z.closeEntry()
        }
        return f
    }

    @Test fun parsesMediaOverlay() {
        val p = EpubParser.parse(narratedEpub())
        val n = p.narration
        assertNotNull(n)
        assertEquals(listOf("OEBPS/audio/c1.mp3"), n!!.audio)
        assertEquals(4, n.clips.size)
        val paras = p.chapters[0].paragraphs
        val owl = n.clips[2]
        assertEquals("The owl woke up.", paras[owl.paragraph].substring(owl.start, owl.end))
        assertEquals(3000L, owl.beginMs); assertEquals(4200L, owl.endMs)
        val away = n.clips[3]
        assertEquals("Then it flew away.", paras[away.paragraph].substring(away.start, away.end))

        assertEquals(listOf("/body/DocFragment[1]/body/h1", "/body/DocFragment[1]/body/p[1]", "/body/DocFragment[1]/body/p[2]"),
            p.xpointers!![0])

        val m = SyncMap(n.clips)
        assertEquals(owl, m.atAudio(0, 3500))
        assertEquals(away, m.atText(away.chapter, away.paragraph, 0))
        assertEquals(1500L, m.atText(owl.chapter, owl.paragraph, 0)!!.beginMs)
    }

    @Test fun clockValues() {
        assertEquals(3_723_500L, SyncMap.parseClock("1:02:03.5"))
        assertEquals(500L, SyncMap.parseClock("500ms"))
        assertEquals(180_000L, SyncMap.parseClock("3min"))
        assertEquals(12_500L, SyncMap.parseClock("12.5"))
    }

    @Test fun koreaderHashMatchesStreamVersion() {
        val f = File.createTempFile("hash", ".bin")
        f.writeBytes(ByteArray(300_000) { (it * 31 % 251).toByte() })
        val a = KoHash.partialMd5(f)
        assertEquals(a, KoHash.partialMd5(f.inputStream()))
        assertTrue(a.length == 32)
    }
}
