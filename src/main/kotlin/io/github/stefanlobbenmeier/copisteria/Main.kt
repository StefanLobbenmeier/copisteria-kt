package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Path
import kotlinx.serialization.json.Json

/** CLI for converting one image or a one-based PDF page range. */
fun main(args: Array<String>) {
    if (args.isEmpty() || args.contentEquals(arrayOf("--help"))) {
        println("Usage: copisteria-kt <image | --pdf score.pdf> [--range 1-4] [--out directory] [--detector 28m|2m]")
        println("Set COPISTERIA_HOME to the upstream checkout and COPISTERIA_PYTHON to its Python executable.")
        return
    }
    val options = mutableMapOf<String, String>()
    val pages = mutableListOf<Path>()
    val flags = setOf("--pdf", "--range", "--out", "--detector", "--device", "--model")
    var index = 0
    while (index < args.size) {
        val arg = args[index++]
        if (arg.startsWith("--")) {
            require(arg in flags && index < args.size) { "Unknown option or missing value for $arg" }
            require(options.put(arg, args[index++]) == null) { "Repeated option $arg" }
        } else {
            pages.add(Path.of(arg))
        }
    }
    val pdf = options["--pdf"]?.let(Path::of)
    require(pdf != null || pages.isNotEmpty()) { "Provide a page image or --pdf" }
    require(pdf != null || "--range" !in options) { "--range requires --pdf" }
    val range = options["--range"] ?: "1"
    val (first, last) = Regex("(\\d+)(?:-(\\d+))?").matchEntire(range)?.destructured
        ?: error("Expected a one-based PDF range such as 1-4")
    val start = first.toInt()
    val end = last.ifEmpty { first }.toInt()
    require(start >= 1 && end >= start) { "Invalid PDF range $range" }
    val detectorName = options["--detector"] ?: java.lang.System.getenv("COPISTERIA_DETECTOR") ?: "28m"
    val detector = Detector.entries.firstOrNull { it.upstreamName == detectorName }
        ?: error("Unknown detector $detectorName, expected 28m or 2m")
    val out = Path.of(options["--out"] ?: "out")
    Copisteria(
        upstream = Path.of(checkNotNull(java.lang.System.getenv("COPISTERIA_HOME")) { "Set COPISTERIA_HOME" }),
        python = Path.of(java.lang.System.getenv("COPISTERIA_PYTHON") ?: "python3"),
        detector = detector,
        device = options["--device"] ?: "cpu",
        evidence = options["--model"]?.let(Path::of),
    ).use { reader ->
        if (pdf != null) require(end <= reader.pageCount(pdf)) { "PDF range exceeds the number of pages" }
        val results = buildList {
            fun record(result: PageResult) {
                add(result)
                println(Json.encodeToString(result))
            }
            pages.forEach { record(reader.runPage(it, out)) }
            if (pdf != null) {
                for (page in start..end) record(reader.runPage(pdf, out, page))
            }
        }
        reader.index(out, results)
    }
}
