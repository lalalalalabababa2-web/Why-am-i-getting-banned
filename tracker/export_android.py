"""Export trained weights to ONNX for the FF Tracker Android app.

    python export_android.py                                   # weights/ff_head.pt
    python export_android.py --weights runs/ff_head/checkpoints/latest.pt

Writes ../ffoverlay/app/src/main/assets/ff_head.onnx (input 1x3x416x416, output 1x6x3549).
"""

import argparse
import shutil
import tempfile
from pathlib import Path

from ultralytics import YOLO

HERE = Path(__file__).resolve().parent
ASSET = HERE.parent / "ffoverlay" / "app" / "src" / "main" / "assets" / "ff_head.onnx"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--weights", default=str(HERE / "weights" / "ff_head.pt"))
    args = ap.parse_args()

    with tempfile.TemporaryDirectory() as tmp:
        # Export next to a copy, so the export doesn't drop files beside the original weights.
        w = Path(tmp) / "ff_head.pt"
        shutil.copy(args.weights, w)
        onnx = YOLO(str(w)).export(format="onnx", imgsz=416, opset=17, simplify=True,
                                   dynamic=False, half=False, device="cpu")
        ASSET.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(onnx, ASSET)
    print(f"wrote {ASSET} ({ASSET.stat().st_size / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()
