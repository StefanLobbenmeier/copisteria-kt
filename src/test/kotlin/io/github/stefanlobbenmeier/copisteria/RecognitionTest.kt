package io.github.stefanlobbenmeier.copisteria

import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecognitionTest {
    @Test
    fun readsGeneratedStaffWithOnnxModels() {
        val models = java.lang.System.getenv("COPISTERIA_MODELS") ?: return
        val work = Files.createTempDirectory("copisteria-onnx-test-")
        try {
            val page = BufferedImage(640, 480, BufferedImage.TYPE_BYTE_GRAY)
            val graphics = page.createGraphics()
            try {
                graphics.color = Color.WHITE
                graphics.fillRect(0, 0, page.width, page.height)
                graphics.color = Color.BLACK
                for (y in 160..200 step 10) graphics.drawLine(40, y, 600, y)
                for (x in listOf(40, 320, 600)) graphics.drawLine(x, 160, x, 200)
                for (x in 80..540 step 70) {
                    graphics.fillOval(x, 174, 13, 9)
                    graphics.drawLine(x + 12, 177, x + 12, 145)
                }
            } finally {
                graphics.dispose()
            }
            val input = work.resolve("staff.png")
            ImageIO.write(page, "png", input.toFile())
            Copisteria(Path.of(models), Detector.Copista2m).use { reader ->
                val result = reader.runPage(input, work)
                assertEquals("staff", result.page)
                assertTrue(result.symbols > 0)
                val musicXml = Files.readString(work.resolve("staff.musicxml"))
                assertTrue(musicXml.contains("<score-partwise"))
                assertTrue(musicXml.contains("<pitch>"), "The generated staff must contain recognized pitched notes")
                assertTrue(Files.isRegularFile(work.resolve("staff.reading.json")))
                assertTrue(Files.isRegularFile(work.resolve("staff.html")))

                val transcription = reader.transcribeImage(input, pageIndex = 3)
                val noteIds = Regex("""<note id="([^"]+)">""").findAll(transcription.musicXml)
                    .map { it.groupValues[1] }.toList()
                assertTrue(noteIds.isNotEmpty())
                assertEquals(noteIds.indices.map { "p3-n$it" }, noteIds)
                assertEquals(noteIds, transcription.noteSources.keys.toList())
                assertTrue(transcription.noteSources.values.all { it in transcription.reading.layout.syms })
                assertTrue(transcription.detectorImageSize in 640..4096)
                assertTrue(transcription.detections.any { it.cls.startsWith("note_") })
                assertTrue(transcription.detections.all { it.xyxy.size == 4 && it.bbox.size == 4 })
                assertTrue(transcription.reading.layout.syms.filter { it.det >= 0 }.all {
                    it.det in transcription.detections.indices
                })
                assertEquals(musicXml, transcription.musicXml.replace(Regex(""" id="p3-n[0-9]+""""), ""))
            }
        } finally {
            work.toFile().deleteRecursively()
        }
    }
}
