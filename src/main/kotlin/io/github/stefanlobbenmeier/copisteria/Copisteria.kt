package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO
import kotlinx.serialization.json.*

/** Reusable session for the exported Copista ONNX models and model metadata in [models]. */
class Copisteria(
    models: Path,
    detector: Detector = Detector.Copista28m,
) : AutoCloseable {
    private val workspace = Files.createTempDirectory("copisteria-kt-")
    private val scanner = PageScanner(workspace)
    private val engine = lazy { RecognitionEngine(models.toAbsolutePath().normalize(), detector, workspace) }
    private var closed = false

    @Synchronized
    fun pageCount(pdf: Path): Int {
        checkOpen()
        return scanner.pageCount(pdf.toAbsolutePath().normalize())
    }

    @Synchronized
    fun page(path: Path, pageNo: Int? = null): Page {
        checkOpen()
        require(pageNo == null || pageNo >= 1) { "PDF page numbers are one-based" }
        return scanner.page(path.toAbsolutePath().normalize(), pageNo)
    }

    @Synchronized
    fun transcribe(path: Path, pageNo: Int? = null, texts: List<TextBox>? = null): String {
        val image = loadImage(page(path, pageNo).path)
        return MusicXmlWriter.write(engine.value.run(image).reading, texts = texts.orEmpty(), image = image)
    }

    /** Reads symbol evidence. The exported graphs do not include attention maps. */
    @Synchronized
    @Suppress("UNUSED_PARAMETER")
    fun read(path: Path, pageNo: Int? = null, attention: Boolean = true): Reading =
        recognize(page(path, pageNo).path)

    /**
     * Transcribes an already rasterized page and associates written MusicXML note IDs with
     * source symbols. [pageIndex] is the zero-based position of this image in the score.
     */
    fun transcribeImage(path: Path, pageIndex: Int): PageTranscription = transcribeImage(path, pageIndex, false)

    /** Optionally resolves octave-clef disagreements from the raster before decoding pitch. */
    @Synchronized
    fun transcribeImage(path: Path, pageIndex: Int, correctOctaveClefs: Boolean): PageTranscription =
        transcribeImage(path, pageIndex, correctOctaveClefs, recoverNotation = false)

    @Synchronized
    fun transcribeImage(path: Path, pageIndex: Int, correctOctaveClefs: Boolean, recoverNotation: Boolean): PageTranscription =
        transcribeImage(path, pageIndex, correctOctaveClefs, recoverNotation, correctStaffLayout = false)

    @Synchronized
    fun transcribeImage(
        path: Path, pageIndex: Int, correctOctaveClefs: Boolean, recoverNotation: Boolean, correctStaffLayout: Boolean,
    ): PageTranscription = transcribeImage(path, pageIndex, correctOctaveClefs, recoverNotation, correctStaffLayout, emptyList())

    @Synchronized
    fun transcribeImage(
        path: Path, pageIndex: Int, correctOctaveClefs: Boolean, recoverNotation: Boolean, correctStaffLayout: Boolean,
        texts: List<TextBox>,
    ): PageTranscription = transcribeImage(path, pageIndex, correctOctaveClefs, recoverNotation, correctStaffLayout) { reading, layout, _ ->
        PageWritingOptions(if (texts.isEmpty()) layout else partLayout(reading, texts), texts)
    }

    /** Places the recognized staves within parts using the supplied positioned labels. */
    fun partLayout(reading: Reading, texts: List<TextBox>): ScorePartLayout = MusicXmlWriter.partLayout(reading, texts)

    /** Allows the caller to interpret the raster and recognized staves before writing. Treat the raster as read-only. */
    @Synchronized
    fun transcribeImage(
        path: Path, pageIndex: Int, correctOctaveClefs: Boolean, recoverNotation: Boolean, correctStaffLayout: Boolean,
        prepare: (Reading, ScorePartLayout, BufferedImage) -> PageWritingOptions,
    ): PageTranscription {
        require(pageIndex >= 0) { "Page index must be nonnegative" }
        checkOpen()
        val image = loadImage(path.toAbsolutePath().normalize())
        val recognized = engine.value.run(image, correctStaffLayout)
        val reading = recognized.reading
        val (partLayout, texts) = prepare(reading, MusicXmlWriter.partLayout(reading), image)
        val octaveClefs = if (correctOctaveClefs) OctaveClefCorrection(reading, image) else null
        val sources = linkedMapOf<String, Sym>()
        val pitchReading = octaveClefs?.reading ?: reading
        val notation = if (recoverNotation) NotationRecovery(pitchReading) else null
        val partNames = ScoreLabels(reading.layout, texts).partNames(partLayout.parts, partLayout.systems)
        val musicXml = MusicXmlWriter.write(notation?.reading ?: pitchReading, partLayout, octaveClefs, notation, texts,
            partNames = partNames, image = image) { symbol ->
            "p${pageIndex}-n${sources.size}".also { sources[it] = symbol }
        }
        return PageTranscription(musicXml, reading, sources.toMap(), partLayout, octaveClefs?.decisions.orEmpty(),
            recognized.detections, recognized.detectorImageSize, notation?.parallel.orEmpty(), notation?.slurs.orEmpty(),
            recognized.staffLayoutDecisions, partNames)
    }

    @Synchronized
    fun runPage(path: Path, out: Path, pageNo: Int? = null): PageResult {
        val page = page(path, pageNo)
        val reading = recognize(page.path)
        val musicXml = MusicXmlWriter.write(reading)
        val changes = reading.tok.mapNotNull { (id, token) ->
            val symbol = reading.layout.syms[id]
            val heads = Json.encodeToJsonElement(token).jsonObject
            val differences = buildJsonObject {
                for ((name, value) in heads) {
                    val head = value as? JsonObject ?: continue
                    val det = head["det"] ?: continue
                    val final = head["v"] ?: continue
                    if (det != final) put(name, JsonArray(listOf(det, final, head["ev"] ?: JsonNull)))
                }
                val real = token.real
                if (symbol.fam != "measure" && (real.det >= 0.5) != (real.p >= 0.5)) {
                    put("real", JsonArray(listOf(JsonPrimitive(real.det), JsonPrimitive(real.p), JsonPrimitive(real.ev))))
                }
            }
            if (differences.isEmpty()) null else buildJsonObject {
                put("sym", id)
                put("cls", symbol.cls)
                put("box", Json.encodeToJsonElement(symbol.box))
                put("staff", symbol.staff)
                put("bar", symbol.bar)
                put("diffs", differences)
                put("context", JsonArray(emptyList()))
            }
        }
        val summary = PageResult(page.stem, reading.tok.size, changes.size, reading.layout.staves.size, reading.layout.systems.size)
        val stem = page.stem
        Files.createDirectories(out)
        Files.writeString(out.resolve("$stem.musicxml"), musicXml)
        Files.writeString(out.resolve("$stem.reading.json"), buildJsonObject {
            put("tokens", Json.encodeToJsonElement(reading.tok))
            put("changes", JsonArray(changes))
            put("staves", summary.staves)
            put("systems", summary.systems)
        }.toString())
        writeViewer(page, out)
        return summary
    }

    @Synchronized
    fun index(out: Path, pages: List<PageResult>) {
        checkOpen()
        Files.createDirectories(out)
        val index = out.resolve("index.json")
        val previous = if (Files.exists(index)) Json.decodeFromString<List<PageResult>>(Files.readString(index)) else emptyList()
        val entries = (previous + pages).associateBy { it.page }.values
        Files.writeString(index, Json.encodeToString(entries))
        val html = buildString {
            append("""<!doctype html><meta charset="utf-8"><title>Copisteria pages</title><h1>Copisteria pages</h1><ul>""")
            for (entry in entries.sortedBy { it.page }) {
                val page = escape(entry.page)
                val href = escape(urlComponent(entry.page))
                append("""<li><a href="$href.html">$page</a> · ${entry.staves} staves · ${entry.symbols} symbols</li>""")
            }
            append("</ul>")
        }
        Files.writeString(out.resolve("index.html"), html)
    }

    private fun recognize(path: Path): Reading = engine.value.run(loadImage(path)).reading

    private fun loadImage(path: Path) = ImageIO.read(path.toFile()) ?: throw IOException("Unsupported page image $path")

    private fun writeViewer(page: Page, out: Path) {
        val content = java.io.ByteArrayOutputStream()
        ImageIO.write(ImageIO.read(page.path.toFile()), "png", content)
        val encoded = Base64.getEncoder().encodeToString(content.toByteArray())
        val title = escape(page.stem)
        val href = escape(urlComponent(page.stem))
        Files.writeString(out.resolve("${page.stem}.html"), """
            <!doctype html><meta charset="utf-8"><title>$title</title>
            <style>body{font:16px system-ui;margin:2rem}img{max-width:100%;height:auto}</style>
            <h1>$title</h1>
            <p><a href="$href.musicxml">MusicXML</a> · <a href="$href.reading.json">Reading JSON</a></p>
            <img alt="Source page" src="data:image/png;base64,$encoded">
        """.trimIndent())
    }

    private fun checkOpen() = check(!closed) { "Copisteria session is closed" }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            if (engine.isInitialized()) engine.value.close()
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    private companion object {
        fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")

        fun urlComponent(value: String): String =
            java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
    }
}
