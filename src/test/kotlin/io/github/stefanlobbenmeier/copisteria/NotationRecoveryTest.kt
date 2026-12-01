package io.github.stefanlobbenmeier.copisteria

import java.awt.Color
import java.awt.image.BufferedImage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotationRecoveryTest {
    @Test
    fun restoresDistinctVoicesOnlyForCorroboratedStems() {
        val notes = listOf(
            symbol(1, "note_quarter", 30.0, 65.0, stem = "up"),
            symbol(2, "note_quarter", 32.0, 68.0, stem = "down"),
            symbol(3, "note_quarter", 52.0, 68.0, stem = "down"),
        )
        fun note(voice: Int, onset: Double) = token("note_quarter").copy(
            voice = Head(1, 0.99, voice), onset = onset, onsetP = 0.99, pos = Head(0, 0.99),
        )
        val source = reading(notes, mapOf(1 to note(1, 0.0), 2 to note(2, 0.0), 3 to note(2, 1.0)))
        val recovery = NotationRecovery(source)

        assertEquals(listOf(ParallelVoiceCorrection(0, 0, 2, 1, 2), ParallelVoiceCorrection(0, 0, 3, 1, 2)), recovery.parallel)
        assertEquals(1, source.tok.getValue(2).voice?.v)
        assertEquals(2, recovery.reading.tok.getValue(2).voice?.v)
        val music = MusicXmlWriter.write(recovery.reading, recovery = recovery)
        assertTrue("<voice>2</voice>" in music)
    }

    @Test
    fun admitsOnlyAdjacentWeakCurvesAndKeepsOriginalProbability() {
        val a = symbol(1, "note_quarter", 30.0, 65.0)
        val b = symbol(2, "note_quarter", 65.0, 65.0)
        val curve = symbol(3, "curve", 47.5, 53.0, width = 35.0)
        val note = token("note_quarter").copy(voice = Head(1, 0.99), pos = Head(0, 0.99))
        val weak = token("curve", 0.4)
        val source = reading(listOf(a, b, curve), mapOf(1 to note, 2 to note, 3 to weak))
        val recovery = NotationRecovery(source)

        assertFalse("<slur" in MusicXmlWriter.write(source))
        val music = MusicXmlWriter.write(recovery.reading, recovery = recovery)
        assertTrue("<slur type=\"start\"" in music)
        assertTrue("<slur type=\"stop\"" in music)
        assertEquals(listOf(SlurRecovery(3, 0, curve.box, 1, 2, 0.4)), recovery.slurs)
        assertEquals(0.4, source.tok.getValue(3).real.p)
        val extra = symbol(4, "note_quarter", 48.0, 65.0)
        val crowded = reading(listOf(a, b, curve, extra), mapOf(1 to note, 2 to note, 3 to weak, 4 to note))
        val uncertain = NotationRecovery(crowded)
        assertFalse("<slur" in MusicXmlWriter.write(uncertain.reading, recovery = uncertain))
        assertTrue(uncertain.slurs.isEmpty())
    }

    @Test
    fun legacyTieCarriesTheAccidentalDespiteANearbyUnrelatedCurve() {
        val first = symbol(1, "note_quarter", 23.0, 65.0)
        val second = symbol(2, "note_quarter", 92.0, 65.0)
        val curve = symbol(3, "curve", 33.0, 55.0, width = 24.0)
        val plain = token("note_quarter").copy(voice = Head(1, 0.99), pos = Head(0, 0.99))
        val source = reading(listOf(first, second, curve), mapOf(
            1 to plain.copy(tie = 0.99, alter = Head(JsonPrimitive(-1), 0.99)),
            2 to plain,
            3 to token("curve"),
        ))
        val recovery = NotationRecovery(source)

        assertFalse("<tie type=\"start\"" in MusicXmlWriter.write(source))
        val music = MusicXmlWriter.write(recovery.reading, recovery = recovery)
        assertTrue("<tie type=\"start\"" in music)
        assertTrue("<tie type=\"stop\"" in music)
        assertEquals(2, Regex("<alter>-1</alter>").findAll(music).count())
    }

    @Test
    fun onsetGapEndsTheTupletBracket() {
        val first = symbol(1, "note_eighth", 25.0, 65.0)
        val second = symbol(2, "note_eighth", 70.0, 65.0)
        val triplet = token("note_eighth").copy(tup = Head("3/2", 0.99), onset = 0.0, onsetP = 0.99)
        val contiguous = reading(listOf(first, second), mapOf(1 to triplet, 2 to triplet.copy(onset = 1.0 / 3)))
        val separated = contiguous.copy(tok = contiguous.tok + (2 to triplet.copy(onset = 1.0)))

        assertTrue("<tuplet type=\"start\"" in MusicXmlWriter.write(contiguous))
        val music = MusicXmlWriter.write(separated)
        assertEquals(2, Regex("<time-modification>").findAll(music).count())
        assertFalse("<tuplet type=" in music)
    }

    @Test
    fun writesExpressionWordsAndEndsDashesAtTheLastReachedNote() {
        val notes = listOf(25.0, 73.0, 92.0).mapIndexed { index, x -> symbol(index + 1, "note_quarter", x, 65.0) }
        val source = reading(notes, notes.associate { it.i to token("note_quarter") })
        val word = TextBox("cresc.", listOf(25.0, 25.0, 44.0, 35.0), "expression")
        val number = word.copy(text = "14")
        val raster = BufferedImage(100, 120, BufferedImage.TYPE_BYTE_GRAY)
        val graphics = raster.createGraphics()
        try {
            graphics.color = Color.WHITE
            graphics.fillRect(0, 0, raster.width, raster.height)
            graphics.color = Color.BLACK
            graphics.drawLine(50, 30, 55, 30)
            graphics.drawLine(62, 24, 62, 36)
            graphics.drawLine(70, 30, 76, 30)
        } finally {
            graphics.dispose()
        }

        val plain = MusicXmlWriter.write(source, texts = listOf(word, number))
        assertTrue("<words>cresc.</words>" in plain)
        assertFalse("<words>14</words>" in plain)
        assertFalse("<dashes" in plain)
        val dashed = MusicXmlWriter.write(source, texts = listOf(word), image = raster) { "n${it.i}" }
        assertTrue(dashed.indexOf("type=\"start\"") in 0 until dashed.indexOf("<note id=\"n1\">"))
        assertTrue(dashed.indexOf("type=\"stop\"") in dashed.indexOf("<note id=\"n2\">") until dashed.indexOf("<note id=\"n3\">"))
    }

    private fun reading(symbols: List<Sym>, tokens: Map<Int, TokenReading>): Reading {
        val measure = symbol(0, "measure", 50.0, 65.0, width = 100.0)
        val staff = Staff(listOf(0), 10.0, 45.0, 85.0, 0.0, 100.0, 0, 0, null)
        val layout = Layout(listOf(measure) + symbols, listOf(staff), listOf(System(listOf(0), listOf(listOf(0)))),
            10.0, 100.0, 120.0, true)
        return Reading(layout, tokens + (0 to token("measure")), emptyMap())
    }

    private fun token(cls: String, real: Double = 0.99) = TokenReading(Presence(real, real, 0.0), Head(cls, 0.99))

    private fun symbol(id: Int, cls: String, x: Double, y: Double, width: Double = 4.0, stem: String? = null): Sym {
        val empty = JsonObject(emptyMap())
        val attrs = if (stem == null) empty else JsonObject(mapOf("stem_dir" to JsonPrimitive(stem)))
        return Sym(id, cls, emptyMap(), 0.99, 1,
            listOf(x - width / 2, y - 2, x + width / 2, y + 2), attrs, empty, empty, 0, 0, false, id, false)
    }
}
