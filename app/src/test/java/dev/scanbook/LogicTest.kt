package dev.scanbook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class LogicTest {
    @Test fun `commands must be the whole utterance`() {
        assertEquals(VoiceCommand.PAUSE, VoiceGrammar.match("pause", 1.0))
        assertEquals(VoiceCommand.START, VoiceGrammar.match("resume scan", 1.0))
        assertEquals(VoiceCommand.RESCAN, VoiceGrammar.match("scan again", 1.0))
        assertNull(VoiceGrammar.match("[unk] resume", 1.0))
        for (word in listOf("finish", "end", "stop")) {
            assertEquals(VoiceCommand.FINISH, VoiceGrammar.match(word, 0.58))
            assertNull(VoiceGrammar.match(word, 0.52))
            assertNull(VoiceGrammar.match("[unk] $word", 1.0))
        }
        assertEquals(VoiceCommand.DELETE_PDF, VoiceGrammar.match("delete scanned pdf", 0.8))
        assertNull(VoiceGrammar.match("[unk] pdf", 1.0))
        assertNull(VoiceGrammar.match("[unk] yes", 1.0))
        assertEquals(VoiceCommand.PAUSE, VoiceGrammar.matchPartial("three pause"))
        assertEquals(VoiceCommand.RESCAN, VoiceGrammar.match("three two scan again one", 1.0))
        assertNull(VoiceGrammar.match("three two one", 1.0))
        assertNull(VoiceGrammar.match("stop scanning", 0.78))
        assertEquals(VoiceCommand.FINISH, VoiceGrammar.match("[unk] finish book", 1.0))
        assertEquals(VoiceCommand.PAUSE, VoiceGrammar.match("[unk] pause", 0.7))
        assertNull(VoiceGrammar.match("[unk] pause [unk]", 1.0))
        assertNull(VoiceGrammar.match("finish book", 0.5))
        assertNull(VoiceGrammar.matchPartial("finish book"))
    }

    @Test fun `rotation maps the upright top left to the right sensor corner`() {
        val p = Pt(0f, 0f)
        assertEquals(Pt(0f, 0f), uprightToRaw(p, 0, 400, 300))
        assertEquals(Pt(0f, 300f), uprightToRaw(p, 90, 400, 300))
        assertEquals(Pt(400f, 300f), uprightToRaw(p, 180, 400, 300))
        assertEquals(Pt(400f, 0f), uprightToRaw(p, 270, 400, 300))
    }

    @Test fun `split gives left then right page sharing the spine`() {
        val (left, right) = BookOutline.DEFAULT.quads(true)
        assertEquals(left[1], right[0])
        assertEquals(left[2], right[3])
        assertTrue(left[0].x < right[0].x)
        assertEquals(1, BookOutline.DEFAULT.quads(false).size)
    }

    @Test fun `points cannot cross and survive saving`() {
        val o = BookOutline.DEFAULT.move(1, Pt(2f, 2f))
        assertTrue(o.points[1].x < o.points[2].x)
        assertTrue(o.points[1].y < o.points[4].y)
        assertEquals(o, BookOutline.decode(o.encode()))
        assertEquals(BookOutline.DEFAULT, BookOutline.decode("junk"))
    }

    @Test fun `pdf index points at every object`() {
        val jpeg = File.createTempFile("page", ".jpg").apply { writeBytes(ByteArray(5000) { it.toByte() }); deleteOnExit() }
        val out = ByteArrayOutputStream()
        PdfWriter(out).use { pdf -> repeat(3) { pdf.addJpeg(jpeg, 1500, 2000) } }
        val pdf = out.toString("ISO-8859-1")
        assertTrue("/Count 3" in pdf)
        val xref = pdf.substringAfter("startxref\n").substringBefore("\n").toInt()
        assertTrue(pdf.startsWith("xref\n0 12\n", xref))
        pdf.substring(xref).lines().drop(3).take(11).forEachIndexed { i, line ->
            assertTrue(pdf.startsWith("${i + 1} 0 obj", line.take(10).toInt()))
        }
    }
}
