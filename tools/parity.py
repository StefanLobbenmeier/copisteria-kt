#!/usr/bin/env python3
"""Compare upstream CLI and Kotlin PDF output locally; input files stay on this machine."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile


def normalize_viewer(data):
    def normalize_svg(match):
        svg = match[0]
        ids = dict.fromkeys(re.findall(rb'\bid="([^"]+)"', svg))
        if not ids:
            return svg
        mapping = {name: str(index).encode() for index, name in enumerate(ids)}
        token = rb'(?<![\w-])(?:' + b"|".join(map(re.escape, sorted(ids, key=len, reverse=True))) + rb')(?![\w-])'
        return re.sub(token, lambda value: b"verovioId" + mapping[value[0]], svg)

    return re.sub(rb"<svg\b.*?</svg>", normalize_svg, data, flags=re.S)


def compare(pdf, page_range, detector, kotlin, root):
    work = root / "upstream"
    work.mkdir()
    # Upstream's CLI writes its raster cache relative to the checkout. Set ROOT in the
    # launcher so the reference run uses an isolated cache without touching that checkout.
    upstream = subprocess.run(
        [os.environ["COPISTERIA_PYTHON"], "-c",
         "from pathlib import Path; from copisteria import pipeline; "
         "pipeline.ROOT = Path.cwd(); pipeline.main()",
         "--pdf", str(pdf), "--range", page_range, "--out", "output", "--detector", detector],
        cwd=work, env={**os.environ, "PYTHONPATH": str(Path(os.environ["COPISTERIA_HOME"]) / "src")},
        check=True, capture_output=True, text=True,
    )
    ours = subprocess.run(
        [kotlin, "--pdf", str(pdf), "--range", page_range, "--out", str(root / "kotlin"), "--detector", detector],
        check=True, capture_output=True, text=True,
    )
    reference = work / "output"
    names = sorted(p.name for p in reference.iterdir())
    if names != sorted(p.name for p in (root / "kotlin").iterdir()):
        raise AssertionError("Output file names differ")
    for name in names:
        expected = (reference / name).read_bytes()
        actual = (root / "kotlin" / name).read_bytes()
        if name.endswith(".html"):
            expected, actual = normalize_viewer(expected), normalize_viewer(actual)
        if expected != actual:
            raise AssertionError(f"Output differs: {name}")
    if list(map(json.loads, upstream.stdout.splitlines())) != list(map(json.loads, ours.stdout.splitlines())):
        raise AssertionError("Page summaries differ")
    return sum(name.endswith(".musicxml") for name in names)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("--detector", default="28m", choices=("28m", "2m"))
    parser.add_argument("--all-pages", action="store_true")
    parser.add_argument("--kotlin", type=Path, default=Path("build/install/copisteria-kt/bin/copisteria-kt"))
    args = parser.parse_args()
    for key in ("COPISTERIA_HOME", "COPISTERIA_PYTHON"):
        os.environ[key] = str(Path(os.environ[key]).expanduser().resolve())
    os.environ["LC_ALL"] = "C"
    source = args.input.expanduser().resolve()
    pdfs = [source] if source.is_file() else sorted(source.rglob("*"))
    seen = set()
    count = pages = failures = 0
    for pdf in pdfs:
        if not pdf.is_file() or pdf.suffix.lower() != ".pdf":
            continue
        with pdf.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").digest()
        if digest in seen:
            continue
        seen.add(digest)
        count += 1
        try:
            info = subprocess.check_output(["pdfinfo", str(pdf)], text=True)
            last = re.search(r"^Pages:\s+(\d+)", info, re.M)[1] if args.all_pages else "1"
            with tempfile.TemporaryDirectory(prefix="copisteria-parity-") as directory:
                matched = compare(pdf, f"1-{last}", args.detector, str(args.kotlin.resolve()), Path(directory))
            pages += matched
            print(f"PASS {matched} page(s) {pdf}", flush=True)
        except (AssertionError, subprocess.CalledProcessError) as error:
            failures += 1
            print(f"FAIL {pdf}: {error}", flush=True)
            if getattr(error, "stderr", None):
                print(error.stderr, flush=True)
    print(f"{pages} matched pages across {count - failures}/{count} unique PDFs", flush=True)
    return int(failures > 0 or count == 0)


if __name__ == "__main__":
    raise SystemExit(main())
