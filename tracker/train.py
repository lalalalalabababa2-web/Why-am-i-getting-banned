"""Fine-tune YOLO11n on Free Fire frames to find enemy heads and bodies.

    python get_data.py
    python train.py                  # Apple GPU on an M-series Mac, else CPU
    python train.py --epochs 30 --imgsz 640

The best checkpoint is copied to weights/ff_head.pt.
"""

import argparse
import shutil
from pathlib import Path

import torch
from ultralytics import YOLO

HERE = Path(__file__).resolve().parent


def pick_device():
    if torch.cuda.is_available():
        return "0"
    if torch.backends.mps.is_available():
        return "mps"
    return "cpu"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--epochs", type=int, default=15)
    ap.add_argument("--imgsz", type=int, default=416,
                    help="416 keeps heads ~28 px wide on 640x360 frames")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--model", default="yolo11n.pt",
                    help="starting weights; downloaded by Ultralytics if missing")
    ap.add_argument("--device", default=None)
    args = ap.parse_args()

    data = HERE / "data.yaml"
    if not data.exists():
        raise SystemExit("run get_data.py first")

    model = YOLO(args.model)
    model.train(
        data=str(data),
        epochs=args.epochs,
        imgsz=args.imgsz,
        batch=args.batch,
        device=args.device or pick_device(),
        cache="ram",
        close_mosaic=3,   # last epochs on plain frames, closer to what it sees live
        patience=6,
        project=str(HERE / "runs"),
        name="ff_head",
        exist_ok=True,
    )

    best = HERE / "runs" / "ff_head" / "weights" / "best.pt"
    (HERE / "weights").mkdir(exist_ok=True)
    shutil.copy(best, HERE / "weights" / "ff_head.pt")
    print(f"saved {HERE / 'weights' / 'ff_head.pt'}")


if __name__ == "__main__":
    main()
