# Copisteria Kotlin

Kotlin/JVM API and CLI for reading sheet music and writing MusicXML. It uses KobiMusic’s [Copisteria](https://github.com/kobimusic/copisteria) models, distributed as ONNX graphs by [MusicOCR](https://huggingface.co/pauldubois98/musicocr-models).

The runtime uses Kotlin for PDF handling and the public API, ONNX Runtime for inference, and MusicOCR’s Apache-2.0 JavaScript reader embedded in the JVM through GraalJS. Install a Java 17+ runtime on Linux x86-64 or ARM64, Apple Silicon macOS, or Windows x86-64. PDF input also needs Poppler (`brew install poppler` or `apt install poppler-utils` on Debian and Ubuntu). Python, PyTorch, and Node.js are unnecessary for inference.

## Model setup

The models are downloaded separately from the library. On macOS and Linux use the pinned, checksum-verifying downloader:

```sh
tools/download-models.sh models 28m
# Optional smaller detector
tools/download-models.sh models 2m
```

With a manual download, place `copista-meta.json`, `copista-evidence.onnx`, and the chosen detector’s trunk and verifier graphs in the same directory. The [pinned model files](https://huggingface.co/pauldubois98/musicocr-models/tree/049d45cf85545b169392bc4376b7cf0570408f44) retain the original model license and attribution.

## Kotlin API

```kotlin
implementation("io.github.stefanlobbenmeier:copisteria-kt:0.2.0-alpha.2")
```

```kotlin
import io.github.stefanlobbenmeier.copisteria.Copisteria
import io.github.stefanlobbenmeier.copisteria.Detector
import java.nio.file.Path

Copisteria(Path.of("models"), Detector.Copista28m).use { reader ->
    val pdf = Path.of("score.pdf")
    val musicXml = reader.transcribe(pdf, pageNo = 1)
    val reading = reader.read(pdf, pageNo = 1)
    println("Read ${reading.layout.staves.size} staves")
    Path.of("page-1.musicxml").toFile().writeText(musicXml)
}
```

Pass an image path and omit `pageNo` for image input. A session reuses the loaded inference graphs and cleans up PDF rasters on close. The models expose symbol evidence but omit attention maps, so `Reading.attn` is empty. The JavaScript reader has no OCR annotation support. The `texts` argument therefore accepts an empty list or null.

## CLI

```sh
./gradlew installDist
build/install/copisteria-kt/bin/copisteria-kt --models models --pdf score.pdf --range 1-4 --out out
build/install/copisteria-kt/bin/copisteria-kt --models models page.png --detector 2m --out out
```

`COPISTERIA_MODELS` can supply the model directory instead of `--models`. PDF ranges are one-based and inclusive and default to page 1. The CLI writes MusicXML, symbol reading JSON, and an HTML page preview with links to both outputs.

## Verification and releases

```sh
tools/download-models.sh models 2m
COPISTERIA_MODELS="$PWD/models" ./gradlew check
```

The optional `tools/parity.py` compares MusicXML against upstream using its Python CLI as a reference. It requires `COPISTERIA_HOME`, `COPISTERIA_PYTHON`, and `COPISTERIA_MODELS`.

A `v<version>` tag builds, signs, and validates the artifacts in [Central Portal](https://central.sonatype.com/publishing/deployments), where a maintainer can approve publication. GitHub Actions uses the `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `MAVEN_SIGNING_KEY` and `MAVEN_SIGNING_PASSWORD` repository secrets.

## License

Apache License 2.0. Based on [Copisteria by KobiMusic](https://github.com/kobimusic/copisteria) and the [MusicOCR JavaScript port](https://github.com/pauldubois98/OpticalMusicRecognition). The [LICENSE](LICENSE) and [NOTICE](NOTICE) are included in the JAR.
