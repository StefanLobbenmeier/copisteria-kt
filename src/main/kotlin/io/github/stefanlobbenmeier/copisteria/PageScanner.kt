package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

internal class PageScanner(private val workspace: Path) {
    private val pdfCaches = mutableMapOf<PdfVersion, Path>()

    fun pageCount(pdf: Path): Int {
        val info = poppler("pdfinfo", listOf(pdf.toString()))
        return Regex("^Pages:\\s+(\\d+)\\s*$", RegexOption.MULTILINE).find(info)
            ?.groupValues?.get(1)?.toInt() ?: throw IOException("Could not determine the page count of $pdf")
    }

    fun page(path: Path, pageNo: Int?): Page {
        if (pageNo == null) {
            val image = readImage(path)
            return Page(path.nameWithoutExtension, path.fileName.toString(), path, 300, image.width, image.height)
        }
        val version = PdfVersion(path, Files.getLastModifiedTime(path), Files.size(path))
        val cache = pdfCaches.getOrPut(version) { Files.createTempDirectory(workspace, "pdf-") }
        val onePage = listOf("-f", pageNo.toString(), "-l", pageNo.toString(), path.toString())
        val info = poppler("pdfinfo", onePage)
        val turn = Regex("^Page\\s+$pageNo rot:\\s+(-?\\d+)", RegexOption.MULTILINE)
            .find(info)?.groupValues?.get(1)?.toInt()?.mod(360) ?: 0
        val base = path.nameWithoutExtension.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_')
        val stem = base + "_p" + pageNo.toString().padStart(2, '0') + if (turn == 0) "" else "_r$turn"
        val png = cache.resolve("$stem.png")
        if (!Files.exists(png)) extract(onePage, png, turn)
        val listing = poppler("pdfimages", listOf("-list") + onePage)
        val dpi = listing.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size > 13 && it[0].toIntOrNull() == pageNo && it[2] == "image" }
            ?.get(12)?.toInt() ?: 300
        val image = readImage(png)
        return Page(stem, "${path.fileName}#$pageNo", png, dpi, image.width, image.height)
    }

    private fun extract(onePage: List<String>, target: Path, turn: Int) {
        val scratch = Files.createTempDirectory(target.parent, "raster-")
        try {
            val prefix = scratch.resolve("page").toString()
            poppler("pdfimages", listOf("-png") + onePage + prefix)
            val embedded = pngFiles(scratch)
            val image = if (embedded.size == 1) {
                grayscale(readImage(embedded.single()), turn)
            } else {
                embedded.forEach(Files::delete)
                poppler("pdftoppm", listOf("-r", "300", "-gray", "-png") + onePage + prefix)
                val rendered = pngFiles(scratch).firstOrNull()
                    ?: throw IOException("Poppler did not render a page for ${target.fileName}")
                grayscale(readImage(rendered), 0)
            }
            val output = scratch.resolve("ready.png")
            check(ImageIO.write(image, "png", output.toFile()))
            Files.move(output, target)
        } finally {
            scratch.toFile().deleteRecursively()
        }
    }

    private fun pngFiles(directory: Path): List<Path> =
        Files.list(directory).use { files -> files.filter { it.extension == "png" }.sorted().toList() }

    private fun readImage(path: Path): BufferedImage =
        ImageIO.read(path.toFile()) ?: throw IOException("Unsupported page image $path")

    private fun grayscale(image: BufferedImage, turn: Int): BufferedImage {
        val sideways = turn == 90 || turn == 270
        val width = if (sideways) image.height else image.width
        val height = if (sideways) image.width else image.height
        val result = BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY)
        val source = image.raster
        val dest = result.raster
        val inputRow = IntArray(image.width)
        val gray = image.type == BufferedImage.TYPE_BYTE_GRAY || image.type == BufferedImage.TYPE_USHORT_GRAY
        for (y in 0 until image.height) {
            if (gray) {
                source.getSamples(0, y, image.width, 1, 0, inputRow)
            } else {
                image.getRGB(0, y, image.width, 1, inputRow, 0, image.width)
            }
            for (x in inputRow.indices) {
                val pixel = inputRow[x]
                val value = if (gray) pixel.coerceAtMost(255) else {
                    // Pillow's RGB-to-L integer coefficients, used by the upstream scanner.
                    val red = (pixel shr 16) and 255
                    val green = (pixel shr 8) and 255
                    val blue = pixel and 255
                    (19595 * red + 38470 * green + 7471 * blue + 32768) shr 16
                }
                when (turn) {
                    90 -> dest.setSample(image.height - y - 1, x, 0, value)
                    180 -> dest.setSample(image.width - x - 1, image.height - y - 1, 0, value)
                    270 -> dest.setSample(y, image.width - x - 1, 0, value)
                    else -> dest.setSample(x, y, 0, value)
                }
            }
        }
        return result
    }

    private fun poppler(command: String, args: List<String>): String {
        val process = try {
            ProcessBuilder(listOf(command) + args).redirectErrorStream(true)
                .apply { environment()["LC_ALL"] = "C" }.start()
        } catch (error: IOException) {
            throw IOException("Could not start $command. PDF input requires Poppler on PATH.", error)
        }
        try {
            val output = process.inputReader(Charsets.UTF_8).use { it.readText() }
            if (process.waitFor() != 0) throw IOException("$command failed: ${output.trim()}")
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private data class PdfVersion(
        val path: Path,
        val modified: java.nio.file.attribute.FileTime,
        val size: Long,
    )
}
