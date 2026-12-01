package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class WriterParityTest {
    @Serializable
    private data class Fixture(
        val reading: Reading, val legacyTies: Boolean, val texts: List<TextBox>, val placement: List<Map<Int, Int>>,
    )

    @Test
    fun declaresBothStavesOfAPartThatEntersAfterTheFirstMeasure() {
        val empty = JsonObject(emptyMap())
        val staves = (0..2).map { index ->
            Staff(listOf(index), 10.0, 60.0 * index, 60.0 * index + 40, 0.0, 100.0,
                if (index == 0) 0 else 1, if (index == 2) 1 else 0, null)
        }
        val symbols = staves.mapIndexed { index, staff ->
            Sym(index, "measure", emptyMap(), 1.0, 1, listOf(staff.x0, staff.y0, staff.x1, staff.y1),
                empty, empty, empty, index, 0, false, index, false)
        }
        val systems = listOf(System(listOf(0), listOf(listOf(0))), System(listOf(1, 2), listOf(listOf(0), listOf(0))))
        val reading = Reading(Layout(symbols, staves, systems, 10.0, 100.0, 180.0, true), emptyMap(), emptyMap())
        val parts = ScorePartLayout(listOf(1, 2), listOf(listOf(0), listOf(1, 2)),
            listOf(mapOf(0 to 0), mapOf(1 to 1, 2 to 2)))

        val latePart = MusicXmlWriter.write(reading, parts).substringAfter("<part id=\"P2\">")
        val firstMeasure = latePart.substringBefore("</measure>")
        assertTrue("<divisions>" in firstMeasure)
        assertTrue("<staves>2</staves>" in firstMeasure)
        assertTrue("<staff>2</staff>" in latePart.substringAfter("</measure>"))
    }

    @Test
    fun keepsRelativeOnsetGapsWhenClippingAMeasureRest() {
        val empty = JsonObject(emptyMap())
        val staves = listOf(
            Staff(listOf(0), 10.0, 0.0, 40.0, 0.0, 100.0, 0, 0, null),
            Staff(listOf(1), 10.0, 60.0, 100.0, 0.0, 100.0, 0, 1, null),
        )
        val classes = listOf("measure", "measure", "rest_half", "mRest_measure", "note_eighth")
        val symbols = classes.mapIndexed { index, label ->
            val staff = minOf(index, 1)
            val box = if (index < 2) listOf(0.0, staves[staff].y0, 100.0, staves[staff].y1)
            else listOf(20.0 * index, 78.0, 20.0 * index + 4, 82.0)
            Sym(index, label, emptyMap(), 1.0, 1, box, empty, empty, empty, staff, 0, false, index, false)
        }
        val tokens = symbols.associate { it.i to TokenReading(Presence(1.0, 1.0, 0.0), Head(it.cls, 1.0)) }.toMutableMap()
        tokens[4] = tokens.getValue(4).copy(onset = 2.0, onsetP = 1.0)
        val layout = Layout(symbols, staves, listOf(System(listOf(0, 1), listOf(listOf(0), listOf(0)))),
            10.0, 100.0, 100.0, true)

        val written = MusicXmlWriter.write(Reading(layout, tokens, emptyMap()))
        assertTrue("<type>half</type>" in written)
        assertTrue("<note print-object=\"no\">" in written)
        assertFalse("<type>eighth</type>" in written)
    }

    @Test
    fun writesTheSameMusicXmlFromTheSameReading() {
        val directory = java.lang.System.getenv("COPISTERIA_WRITER_PARITY")?.let(Path::of) ?: return
        val inputs = directory.listDirectoryEntries("*.json").sorted()
        assertTrue(inputs.isNotEmpty(), "No reading fixtures in $directory")
        val failures = inputs.mapNotNull { input ->
            val name = input.nameWithoutExtension
            val fixture = Json.decodeFromString<Fixture>(input.readText())
            assertEquals(fixture.placement, MusicXmlWriter.partLayout(fixture.reading, fixture.texts).systems, name)
            val referenceXml = directory.resolve("$name.musicxml").readText()
            val raster = directory.resolve("$name.image").takeIf { it.exists() }
                ?.let { checkNotNull(ImageIO.read(it.toFile())) }
            val candidateXml = MusicXmlWriter.write(fixture.reading, texts = fixture.texts,
                legacyTies = fixture.legacyTies, image = raster)
            if (referenceXml == candidateXml) return@mapNotNull null
            val expected = referenceXml.split('\n')
            val actual = candidateXml.split('\n')
            val line = (0 until maxOf(expected.size, actual.size)).firstOrNull {
                expected.getOrNull(it) != actual.getOrNull(it)
            }
            checkNotNull(line)
            val reference = expected.drop(line).take(4).joinToString("\n")
            val candidate = actual.drop(line).take(4).joinToString("\n")
            "$name, line ${line + 1}\nPython\n$reference\nKotlin\n$candidate"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n\n"))
    }
}
