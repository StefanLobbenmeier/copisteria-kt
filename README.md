# Copisteria Kotlin

Kotlin/JVM API and CLI for KobiMusic’s [Copisteria](https://github.com/kobimusic/copisteria) optical music recognition engine. It reads sheet music pages and writes MusicXML, symbol readings, and an HTML viewer.

This alpha implements PDF page handling and the public API in Kotlin. A reusable Python worker runs upstream’s symbol detector, evidence model, layout, and MusicXML writer. It uses the original copista-28m and copista-2m checkpoints. The JAR requires an upstream checkout and Python at runtime.

## Runtime setup

Use Java 17 or later, Python 3.12, and Poppler for PDFs (`brew install poppler` on macOS or `apt install poppler-utils` on Debian and Ubuntu).

```sh
git clone https://github.com/kobimusic/copisteria.git
git -C copisteria checkout 2be4a9d88c15fd6b36fe7c97e0fa816f08804570
python3.12 -m venv .venv
.venv/bin/pip install ./copisteria verovio huggingface_hub
.venv/bin/hf download kobimusic/copista-28m --include '*.pt' --local-dir copisteria/models
# Optional smaller detector
.venv/bin/hf download kobimusic/copista-2m --include '*.pt' --local-dir copisteria/models

export COPISTERIA_HOME="$PWD/copisteria"
export COPISTERIA_PYTHON="$PWD/.venv/bin/python"
```

Use trusted checkpoints from KobiMusic. The upstream PyTorch loader deserializes them as Python objects.

## Kotlin API

Maven Central release coordinates are `io.github.StefanLobbenmeier:copisteria-kt:0.1.0-alpha.1`.

```kotlin
import io.github.stefanlobbenmeier.copisteria.Copisteria
import io.github.stefanlobbenmeier.copisteria.Detector
import java.nio.file.Path

Copisteria(
    upstream = Path.of("copisteria"),
    python = Path.of(".venv/bin/python"),
    detector = Detector.Copista28m,
).use { reader ->
    val pdf = Path.of("score.pdf")
    val musicXml = reader.transcribe(pdf, pageNo = 1)
    val reading = reader.read(pdf, pageNo = 1)
    val summary = reader.runPage(pdf, out = Path.of("out"), pageNo = 1)
    println("Read ${summary.symbols} symbols on ${reading.layout.staves.size} staves")
    Path.of("page-1.musicxml").toFile().writeText(musicXml)
}
```

Pass a page image and omit `pageNo` to read the image directly. `transcribe` accepts optional OCR text boxes and returns MusicXML. `read` returns the layout, symbol readings and attention. `runPage` writes the original upstream output formats, including the upstream JSON field names. Kotlin properties such as `attrDist` and `onsetBeatP` use camelCase. The session loads the evidence model once and cleans up its temporary PDF rasters on close.

## CLI

```sh
./gradlew installDist
build/install/copisteria-kt/bin/copisteria-kt --pdf score.pdf --range 1-4 --out out
build/install/copisteria-kt/bin/copisteria-kt page.png --detector 2m --out out
```

The PDF range is one-based and inclusive, with page 1 as the default. The CLI writes per-page MusicXML, reading JSON, HTML and an index.

## Verification

```sh
./gradlew check installDist
python3.12 tools/parity.py /path/to/pdfs --all-pages --detector 28m
```

The comparison runs both CLIs, checks MusicXML and reading JSON byte for byte, and compares the HTML after normalizing Verovio’s randomized SVG identifiers. It also checks page summaries and indexes. Omit `--all-pages` to check the first page of each distinct PDF.

## Releases

A `v<version>` tag builds and signs the JAR, sources, documentation and POM. GitHub Actions uploads them using Central Portal credentials and leaves the deployment for approval in [Central Portal](https://central.sonatype.com/publishing). The workflow can be rerun from that tag through Actions if needed.

Configure the repository secrets `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `MAVEN_SIGNING_KEY` and `MAVEN_SIGNING_PASSWORD`. The signing key is an ASCII-armored private PGP key with its public key available to Maven Central. The namespace comes from [GitHub sign-in to Central Portal](https://central.sonatype.org/register/namespace/).

## License and attribution

Apache License 2.0. Based on [copisteria by KobiMusic](https://github.com/kobimusic/copisteria), copyright 2026 KobiMusic. The upstream [LICENSE](LICENSE) and [NOTICE](NOTICE) are included in the repository and packaged JAR.
