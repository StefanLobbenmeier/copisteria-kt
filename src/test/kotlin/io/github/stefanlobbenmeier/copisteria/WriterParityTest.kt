package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class WriterParityTest {
    @Serializable
    private data class Fixture(val reading: Reading, val legacyTies: Boolean)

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
    fun writesTheSameMusicXmlFromTheSameReading() {
        val directory = java.lang.System.getenv("COPISTERIA_WRITER_PARITY")?.let(Path::of) ?: return
        val inputs = directory.listDirectoryEntries("*.json").sorted()
        assertTrue(inputs.isNotEmpty(), "No reading fixtures in $directory")
        val failures = inputs.mapNotNull { input ->
            val name = input.nameWithoutExtension
            val fixture = Json.decodeFromString<Fixture>(input.readText())
            val referenceXml = directory.resolve("$name.musicxml").readText()
            val candidateXml = MusicXmlWriter.write(fixture.reading, legacyTies = fixture.legacyTies)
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
