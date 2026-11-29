#!/usr/bin/env python3
"""Compare upstream CLI and Kotlin PDF output locally; input files stay on this machine."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile


def normalize_viewer(data):
    svg_pattern = rb"<svg\b.*?</svg>"
    svg_pages = re.findall(svg_pattern, data, flags=re.S)
    ids = dict.fromkeys(name for svg in svg_pages for name in re.findall(rb'\bid="([^"]+)"', svg))
    continuation = rb'(?<= )id-([a-z][a-z0-9]+)(?=[ "])'
    ids.update(dict.fromkeys(name for svg in svg_pages for name in re.findall(continuation, svg)))
    if not ids:
        return data
    mapping = {name: b"verovioId" + str(index).encode() for index, name in enumerate(ids)}
    token = rb'(?<![\w-])(?:' + b"|".join(map(re.escape, sorted(ids, key=len, reverse=True))) + rb')(?![\w-])'

    def normalize_svg(match):
        svg = re.sub(continuation, lambda value: b"id-" + mapping[value[1]], match[0])
        return re.sub(token, lambda value: mapping[value[0]], svg)

    return re.sub(svg_pattern, normalize_svg, data, flags=re.S)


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
    for name in sorted(names, key=lambda name: name.endswith(".html")):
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
    parser.add_argument("--jobs", type=int, default=1)
    args = parser.parse_args()
    # Preserve virtualenv symlinks so Python can locate pyvenv.cfg.
    for key in ("COPISTERIA_HOME", "COPISTERIA_PYTHON"):
        os.environ[key] = str(Path(os.environ[key]).expanduser().absolute())
    os.environ["LC_ALL"] = "C"
    source = args.input.expanduser().resolve()
    pdfs = [source] if source.is_file() else sorted(source.rglob("*"))
    seen = set()
    distinct = []
    for pdf in pdfs:
        if not pdf.is_file() or pdf.suffix.lower() != ".pdf":
            continue
        with pdf.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").digest()
        if digest not in seen:
            seen.add(digest)
            distinct.append(pdf)

    def verify(pdf):
        try:
            last = "1"
            if args.all_pages:
                info = subprocess.check_output(["pdfinfo", str(pdf)], text=True)
                last = re.search(r"^Pages:\s+(\d+)", info, re.M)[1]
            with tempfile.TemporaryDirectory(prefix="copisteria-parity-") as directory:
                matched = compare(pdf, f"1-{last}", args.detector, str(args.kotlin.resolve()), Path(directory))
            print(f"PASS {matched} page(s) {pdf}", flush=True)
            return matched
        except (AssertionError, subprocess.CalledProcessError) as error:
            print(f"FAIL {pdf}: {error}", flush=True)
            if getattr(error, "stderr", None):
                print(error.stderr, flush=True)
            return 0

    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        results = list(pool.map(verify, distinct))
    count, pages, failures = len(results), sum(results), results.count(0)
    print(f"{pages} matched pages across {count - failures}/{count} unique PDFs", flush=True)
    return int(failures > 0 or count == 0)


if __name__ == "__main__":
    raise SystemExit(main())
