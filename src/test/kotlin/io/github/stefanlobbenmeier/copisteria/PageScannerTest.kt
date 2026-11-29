package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PageScannerTest {
    @Test
    fun rotatedVectorPageUsesPopplerAndSeparatesEqualFileNames() {
        val work = Files.createTempDirectory("copisteria-scanner-test-")
        try {
            val scanner = PageScanner(work)
            val paths = (1..2).map { dir ->
                Files.createDirectory(work.resolve(dir.toString())).resolve("Same name.pdf").also {
                    Files.writeString(it, minimalPdf())
                }
            }
            assertEquals(1, scanner.pageCount(paths[0]))
            val first = scanner.page(paths[0], 1)
            val second = scanner.page(paths[1], 1)
            assertEquals("Same_name_p01_r90", first.stem)
            assertEquals("Same name.pdf#1", first.source)
            assertEquals(300, first.dpi)
            assertEquals(150, first.width)
            assertEquals(300, first.height)
            assertNotEquals(first.path, second.path)
            val raster = ImageIO.read(first.path.toFile()).raster
            assertEquals(255, raster.getSample(10, 250, 0))
            assertEquals(0, raster.getSample(140, 10, 0))
        } finally {
            work.toFile().deleteRecursively()
        }
    }

    private fun minimalPdf(): String = buildString {
        val content = "0 g 0 18 36 18 re f\n"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Count 1 /Kids [3 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 72 36] /Rotate 90 /Contents 4 0 R >>",
            "<< /Length ${content.length} >>\nstream\n${content}endstream",
        )
        append("%PDF-1.4\n")
        val offsets = objects.mapIndexed { index, obj ->
            length.also { append("${index + 1} 0 obj\n$obj\nendobj\n") }
        }
        val xref = length
        append("xref\n0 5\n0000000000 65535 f \n")
        offsets.forEach { append("${it.toString().padStart(10, '0')} 00000 n \n") }
        append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }
}
