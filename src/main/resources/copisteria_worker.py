"""JSON-lines adapter to KobiMusic's Copisteria. Licensed under Apache-2.0."""
from dataclasses import asdict
import contextlib
import json
import os
from pathlib import Path
import sys
import traceback

protocol = sys.stdout
home, detector, device, evidence = sys.argv[1:]
sys.path.insert(0, str(Path(home) / "src"))
os.environ["COPISTERIA_DETECTOR"] = detector


def encode(value):
    if hasattr(value, "tolist"):
        return value.tolist()
    raise TypeError(f"Unsupported Copisteria value: {type(value).__name__}")


def run():
    from copisteria import pipeline, read
    from copisteria.revise import read_revised
    from copisteria.vision.page.scan import from_png
    from copisteria.paths import EVIDENCE

    model = None

    def get_model():
        nonlocal model
        if model is None:
            model = read.load_model(evidence or EVIDENCE, device)
        return model

    def dispatch(request):
        operation = request["op"]
        if operation == "index":
            pipeline.index(Path(request["path"]), request["pages"], evidence or EVIDENCE)
            return None
        scan = from_png(request["path"])
        if operation == "runPage":
            return pipeline.run_page(scan.path, get_model(), Path(request["out"]), device)
        texts = request.get("texts")
        if operation == "transcribe":
            return pipeline.transcribe(scan.path, get_model(), texts, device)
        image = scan.image()
        dets, cands, feats = pipeline.inputs(scan.path, get_model())
        reading = read_revised(dets, image.width, image.height, model, device=device,
                               attention=request.get("attention", True), image=image, cands=cands, feats=feats)
        return asdict(reading)

    protocol.write('{"ok":true}\n')
    protocol.flush()
    for line in sys.stdin:
        try:
            result = json.dumps({"result": dispatch(json.loads(line))}, default=encode, allow_nan=False)
        except Exception as error:
            traceback.print_exc()
            result = json.dumps({"error": f"{type(error).__name__}: {error}"})
        protocol.write(result + "\n")
        protocol.flush()


with contextlib.redirect_stdout(sys.stderr):
    run()
