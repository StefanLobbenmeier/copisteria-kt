package io.github.stefanlobbenmeier.copisteria

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MultiMeasureRestTest {
    @Test
    fun expandsOnlyAReadablyNumberedRestInASinglePart() {
        val empty = JsonObject(emptyMap())
        fun symbol(index: Int, label: String, box: Box) =
            Sym(index, label, emptyMap(), 0.99, 1, box, empty, empty, empty, 0, 0, false, index, false)
        val symbols = listOf(
            symbol(0, "measure", listOf(10.0, 50.0, 130.0, 90.0)),
            symbol(1, "multiRest", listOf(30.0, 60.0, 90.0, 80.0)),
        )
        val staff = Staff(listOf(0), 10.0, 50.0, 90.0, 10.0, 130.0, 0, 0, null)
        val layout = Layout(symbols, listOf(staff), listOf(System(listOf(0), listOf(listOf(0)))),
            10.0, 140.0, 120.0, true)
        val tokens = symbols.associate { it.i to TokenReading(Presence(0.99, 1.0, 0.0), Head(it.cls, 1.0)) }
        val reading = Reading(layout, tokens, emptyMap())
        val marker = TextBox("4", listOf(58.0, 35.0, 65.0, 45.0), "unknown")
        val unrelated = marker.copy(xyxy = listOf(91.0, 35.0, 100.0, 45.0))
        val music = MusicXmlWriter.write(reading, texts = listOf(unrelated, marker))
        assertTrue("<multiple-rest>4</multiple-rest>" in music)
        assertEquals(listOf("1", "2", "3", "4"),
            Regex("<measure number=\"([0-9]+)\"").findAll(music).map { it.groupValues[1] }.toList())
        assertFalse("<multiple-rest>" in MusicXmlWriter.write(reading, texts = listOf(unrelated)))
    }
}
