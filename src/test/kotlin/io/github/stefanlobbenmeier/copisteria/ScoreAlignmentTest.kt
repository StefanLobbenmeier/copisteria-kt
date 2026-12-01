package io.github.stefanlobbenmeier.copisteria

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject

class ScoreAlignmentTest {
    @Test
    fun usesInstrumentLabelsToPlaceAStaffInAShorterSystem() {
        val staves = (0..2).map { index ->
            Staff(listOf(index), 10.0, 100.0 * index, 100.0 * index + 40.0, 100.0, 400.0,
                if (index == 2) 1 else 0, index % 2, null)
        }
        val empty = JsonObject(emptyMap())
        val symbols = staves.mapIndexed { index, staff ->
            Sym(index, "measure", emptyMap(), 1.0, 1, listOf(staff.x0, staff.y0, staff.x1, staff.y1),
                empty, empty, empty, index, 0, false, index, false)
        }
        val systems = listOf(System(listOf(0, 1), listOf(listOf(0), listOf(0))), System(listOf(2), listOf(listOf(0))))
        val tokens = staves.indices.associateWith {
            TokenReading(Presence(1.0, 1.0, 0.0), Head("measure", 1.0), clef = Head(if (it == 1) "F4" else "G2", 1.0))
        }
        val source = Reading(Layout(symbols, staves, systems, 10.0, 400.0, 250.0, true), tokens, emptyMap())
        val labels = listOf("Flute", "Violoncello", "Vc.").zip(staves).map { (name, staff) ->
            TextBox(name, listOf(30.0, staff.mid - 5, 65.0, staff.mid + 5), "label")
        }

        assertEquals(mapOf(0 to 2), MusicXmlWriter.partLayout(source).systems.last())
        assertEquals(mapOf(1 to 2), MusicXmlWriter.partLayout(source, labels).systems.last())
        assertEquals(mapOf(0 to 2),
            MusicXmlWriter.partLayout(source, labels.dropLast(1) + labels.last().copy(role = "pgHead_title")).systems.last())
    }

    @Test
    fun resolvesAliasesKeysAndContextUsingThePinnedInstrumentIndex() {
        val matcher = InstrumentLabels(emptyList())
        assertEquals("a-clarinet", matcher.match("2nd Clarinet in A")?.id)
        assertEquals("flute", matcher.match("Flöte")?.id)
        assertEquals(InstrumentLabels.Match("trumpet", InstrumentLabels.MatchKind.FUZZY), matcher.match("Trumpe1"))
        assertEquals("baritone-horn", matcher.match("Baritone")?.id)
        assertEquals("alto-saxophone", matcher.match("1st Alto")?.id)
        assertEquals("alto", InstrumentLabels(listOf("Choir")).match("Alto")?.id)
        assertEquals("eb-alto-horn", InstrumentLabels(listOf("Cornet", "Repiano")).match("Horn")?.id)
        assertNull(matcher.match("A page title with no instrument name"))
    }

    @Test
    fun labelsAreAssignedJointlyWithTheSameTieBreakAsPython() {
        assertContentEquals(intArrayOf(1, 0), minimumCostColumns(arrayOf(
            doubleArrayOf(0.0, 1.0, 3.0, 1e9), doubleArrayOf(0.2, 9.0, 1e9, 3.0),
        )))
        assertContentEquals(intArrayOf(0, 1, 2), minimumCostColumns(arrayOf(
            doubleArrayOf(0.0, 1.0, 1.0), doubleArrayOf(0.0, 1.0, 1.0), doubleArrayOf(0.0, 0.0, 0.0),
        )))
    }
}
