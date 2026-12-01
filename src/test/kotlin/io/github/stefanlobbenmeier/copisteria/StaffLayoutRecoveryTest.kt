package io.github.stefanlobbenmeier.copisteria

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class StaffLayoutRecoveryTest {
    @Test
    fun onlyDistinctConfidentNoteColumnsRecoverAWeakStaff() {
        val existing = Staff(emptyList(), 10.0, 20.0, 60.0, 20.0, 160.0, -1, -1, null)
        val box = symbol(0, "measure", 80.0, 0.06, listOf(20.0, 120.0, 140.0, 160.0))
        val notes = listOf(40.0, 42.0, 65.0, 90.0).mapIndexed { i, x ->
            symbol(i + 1, "note_quarter", x, 0.9, listOf(x - 2, 133.0, x + 2, 137.0),
                JsonObject(mapOf("staff_position" to JsonPrimitive("1"))),
                JsonObject(mapOf("staff_position" to JsonPrimitive(0.95))))
        }
        val decisions = mutableListOf<StaffLayoutDecision>()
        assertEquals(listOf(existing), StaffLayoutRecovery.recover(listOf(box) + notes.take(3), listOf(existing), decisions))
        assertEquals(2, StaffLayoutRecovery.recover(listOf(box) + notes, listOf(existing), decisions).size)
        assertEquals(listOf(StaffLayoutDecision("recovered", top = 120.0, bottom = 160.0, supportingColumns = 3)), decisions)
    }

    @Test
    fun keepsConfidentMusicWhenItDisagreesWithTheLineStart() {
        val staff = Staff(emptyList(), 10.0, 20.0, 60.0, 10.0, 160.0, -1, -1, 80.0)
        val note = symbol(0, "note_quarter", 42.0, 0.9, listOf(40.0, 37.0, 44.0, 43.0))
        val decisions = mutableListOf<StaffLayoutDecision>()
        assertEquals(listOf(staff), StaffLayoutRecovery.restoreStarts(listOf(note), listOf(staff), decisions))
        assertEquals("review", decisions.single().decision)
        decisions.clear()
        assertEquals(80.0, StaffLayoutRecovery.restoreStarts(emptyList(), listOf(staff), decisions).single().x0)
        assertEquals("applied", decisions.single().decision)
    }

    private fun symbol(
        id: Int, kind: String, x: Double, probability: Double, box: Box,
        attributes: JsonObject = JsonObject(emptyMap()), scores: JsonObject = JsonObject(emptyMap()),
    ): Sym {
        check((box[0] + box[2]) / 2 == x)
        return Sym(id, kind, emptyMap(), probability, 1, box, attributes, scores, JsonObject(emptyMap()), -1, -1, false, id, false)
    }
}
