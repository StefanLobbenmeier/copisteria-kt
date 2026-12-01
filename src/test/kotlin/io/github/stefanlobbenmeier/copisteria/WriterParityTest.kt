package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class WriterParityTest {
    @Serializable
    private data class Fixture(val reading: Reading, val legacyTies: Boolean)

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
