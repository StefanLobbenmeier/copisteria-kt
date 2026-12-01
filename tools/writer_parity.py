#!/usr/bin/env python3
"""Replay Python worker recognition snapshots through both MusicXML writers, without running inference.

Run with the reference Copisteria Python environment and its src directory on PYTHONPATH.
Pass a snapshot file or a directory containing page-*-recognition.json files.
"""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory

from PIL import Image

from copisteria.front import Layout, Staff, Sym, System
from copisteria.read import Reading
from copisteria.write import _align_systems, _plan_parts, write


def prepare(snapshot, destination, legacy_ties, texts, image):
    reading = json.loads(snapshot.read_text())["reading"]
    layout = reading["layout"]
    source_layout = Layout(
        **{
            **layout,
            "syms": [
                Sym(**{**symbol, "post": {int(key): value for key, value in symbol["post"].items()}})
                for symbol in layout["syms"]
            ],
            "staves": [Staff(**staff) for staff in layout["staves"]],
            "systems": [System(**system) for system in layout["systems"]],
        }
    )
    tokens = {int(index): token for index, token in reading["tok"].items()}
    decoded = Reading(source_layout, tokens)
    if image is None:
        reference = write(decoded, texts=texts)
    else:
        with Image.open(image) as raster:
            reference = write(decoded, texts=texts, image=raster)
        shutil.copyfile(image, destination.with_suffix(".image"))
    placement = _align_systems(decoded, _plan_parts(decoded), texts)
    for symbol in layout["syms"]:
        symbol["attrP"] = symbol.pop("attr_p")
        symbol["attrDist"] = symbol.pop("attr_dist")
    for staff in layout["staves"]:
        staff["lineX0"] = staff.pop("line_x0")
    # Neither writer reads attention weights.
    reading["attn"] = {}
    destination.with_suffix(".json").write_text(json.dumps(dict(
        reading=reading, legacyTies=legacy_ties, texts=texts, placement=placement,
    )))
    destination.with_suffix(".musicxml").write_text(reference)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, nargs="+")
    parser.add_argument("--legacy-ties", action="store_true", help="use the tie rule from the pinned Rechoir worker")
    parser.add_argument("--texts", "--alignment-text", type=Path, help="JSON text boxes to apply to one snapshot")
    parser.add_argument("--image", type=Path, help="raster to apply to one snapshot")
    args = parser.parse_args()
    snapshots = sorted({
        snapshot.resolve()
        for path in args.input
        for snapshot in ([path] if path.is_file() else path.rglob("page-*-recognition.json"))
    })
    if not snapshots:
        parser.error("No recognition snapshots found")
    if (args.texts or args.image) and len(snapshots) != 1:
        parser.error("--texts and --image require a single recognition snapshot")
    texts = json.loads(args.texts.read_text()) if args.texts else []
    with TemporaryDirectory(prefix="copisteria-writer-parity-") as directory:
        for index, snapshot in enumerate(snapshots, 1):
            name = f"{index}-{snapshot.stem}"
            print(f"{name} = {snapshot}", flush=True)
            prepare(snapshot, Path(directory) / name, args.legacy_ties, texts, args.image)
        root = Path(__file__).resolve().parents[1]
        result = subprocess.run(
            ["./gradlew", "test", "--tests", "*WriterParityTest"],
            cwd=root, env={**os.environ, "COPISTERIA_WRITER_PARITY": directory},
        )
    return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
