package io.github.stefanlobbenmeier.copisteria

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
