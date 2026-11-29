package io.github.stefanlobbenmeier.copisteria

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.*

/**
 * A reusable recognition session. Calls are serialized and the model stays loaded until [close].
 * [upstream] is the trusted Copisteria source checkout with its published checkpoints.
 */
class Copisteria(
    upstream: Path,
    python: Path = Path.of("python3"),
    detector: Detector = Detector.Copista28m,
    device: String = "cpu",
    evidence: Path? = null,
) : AutoCloseable {
    private val process: Process
    private val workspace: Path
    private val scanner: PageScanner
    private val input: java.io.BufferedWriter
    private val output: java.io.BufferedReader
    private var closed = false

    init {
        val home = upstream.toAbsolutePath().normalize()
        require(Files.isRegularFile(home.resolve("src/copisteria/pipeline.py"))) {
            "Expected a Copisteria source checkout at $home"
        }
        workspace = Files.createTempDirectory("copisteria-kt-")
        scanner = PageScanner(workspace)
        var child: Process? = null
        try {
            val script = workspace.resolve("copisteria_worker.py")
            checkNotNull(javaClass.getResourceAsStream("/copisteria_worker.py")).use {
                Files.copy(it, script)
            }
            val executable = if (python.nameCount == 1 && !python.isAbsolute) python else python.toAbsolutePath()
            process = ProcessBuilder(
                executable.toString(), "-u", script.toString(), home.toString(), detector.upstreamName, device,
                evidence?.toAbsolutePath()?.toString().orEmpty(),
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            child = process
            input = process.outputWriter(Charsets.UTF_8)
            output = process.inputReader(Charsets.UTF_8)
            if (output.readLine() != """{"ok":true}""") {
                throw IOException("Copisteria worker failed to start. See its stderr for details.")
            }
        } catch (error: Exception) {
            child?.destroyForcibly()?.waitFor()
            workspace.toFile().deleteRecursively()
            throw error
        }
    }

    @Synchronized
    fun pageCount(pdf: Path): Int {
        check(!closed) { "Copisteria session is closed" }
        return scanner.pageCount(pdf.toAbsolutePath().normalize())
    }

    @Synchronized
    fun page(path: Path, pageNo: Int? = null): Page {
        check(!closed) { "Copisteria session is closed" }
        require(pageNo == null || pageNo >= 1) { "PDF page numbers are one-based" }
        return scanner.page(path.toAbsolutePath().normalize(), pageNo)
    }

    fun transcribe(path: Path, pageNo: Int? = null, texts: List<TextBox>? = null): String =
        request("transcribe", path, pageNo) {
            if (texts != null) put("texts", Json.encodeToJsonElement(texts))
        }.jsonPrimitive.content

    fun read(path: Path, pageNo: Int? = null, attention: Boolean = true): Reading =
        Json.decodeFromJsonElement(request("read", path, pageNo) { put("attention", attention) })

    fun runPage(path: Path, out: Path, pageNo: Int? = null): PageResult =
        Json.decodeFromJsonElement(request("runPage", path, pageNo) { put("out", out.toAbsolutePath().toString()) })

    /** Updates the HTML and JSON indexes in an output directory. */
    fun index(out: Path, pages: List<PageResult>) {
        request("index", out) { put("pages", Json.encodeToJsonElement(pages)) }
    }

    @Synchronized
    private fun request(
        operation: String,
        path: Path,
        pageNo: Int? = null,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement {
        check(!closed) { "Copisteria session is closed" }
        val image = if (pageNo == null) path.toAbsolutePath().normalize() else page(path, pageNo).path
        val message = buildJsonObject {
            put("op", operation)
            put("path", image.toString())
            extra()
        }
        input.write(message.toString())
        input.newLine()
        input.flush()
        val line = output.readLine() ?: throw IOException("Copisteria worker exited. See its stderr for details.")
        val reply = Json.parseToJsonElement(line).jsonObject
        reply["error"]?.let { throw IOException(it.jsonPrimitive.content) }
        return reply.getValue("result")
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        process.destroyForcibly()
        try {
            process.waitFor()
        } finally {
            try {
                input.close()
            } finally {
                try {
                    output.close()
                } finally {
                    workspace.toFile().deleteRecursively()
                }
            }
        }
    }
}
