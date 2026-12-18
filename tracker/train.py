"""Fine-tune YOLO11n on Free Fire frames to find enemy heads and bodies.

    python get_data.py
    python train.py                  # Apple GPU on an M-series Mac, else CPU
    python train.py --epochs 40 --imgsz 640

Writes a checkpoint every --ckpt-every training images to runs/ff_head/checkpoints/
(img_000512.pt, img_001024.pt, ... and latest.pt), plus Ultralytics' own best.pt and
last.pt at each epoch end. The best one is copied to weights/ff_head.pt at the end.
Any checkpoint loads like normal weights: python track.py --weights <checkpoint>.
"""

import argparse
import shutil
from copy import deepcopy
from datetime import datetime
from pathlib import Path

import torch
from ultralytics import YOLO, __version__

HERE = Path(__file__).resolve().parent


def pick_device():
    if torch.cuda.is_available():
        return "0"
    if torch.backends.mps.is_available():
        return "mps"
    return "cpu"


def checkpoint_every(n_images):
    """Callback: save the EMA weights each time another n_images have been trained on."""
    state = {"next": n_images}

    def on_train_batch_end(trainer):
        seen = (trainer.epoch * len(trainer.train_loader) + trainer.batch_i_done) * trainer.batch_size
        if seen < state["next"]:
            return
        state["next"] = (seen // n_images + 1) * n_images
        out = trainer.save_dir / "checkpoints"
        out.mkdir(exist_ok=True)
        ckpt = {
            "epoch": trainer.epoch,
            "images_seen": seen,
            "model": None,
            "ema": deepcopy(trainer.ema.ema).half(),
            "train_args": vars(trainer.args),
            "date": datetime.now().isoformat(),
            "version": __version__,
        }
        path = out / f"img_{seen:07d}.pt"
        torch.save(ckpt, path)
        shutil.copy(path, out / "latest.pt")

    return on_train_batch_end


def count_batches(trainer):
    # Ultralytics doesn't expose the batch index to callbacks, so count it here.
    trainer.batch_i_done = getattr(trainer, "batch_i_done", 0) + 1


def reset_batches(trainer):
    trainer.batch_i_done = 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--epochs", type=int, default=25)
    ap.add_argument("--imgsz", type=int, default=416,
                    help="416 keeps heads ~28 px wide on 640x360 frames")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--ckpt-every", type=int, default=500, help="training images per checkpoint")
    ap.add_argument("--model", default="yolo11n.pt",
                    help="starting weights; downloaded by Ultralytics if missing")
    ap.add_argument("--device", default=None)
    args = ap.parse_args()

    data = HERE / "data.yaml"
    if not data.exists():
        raise SystemExit("run get_data.py first")

    model = YOLO(args.model)
    model.add_callback("on_train_epoch_start", reset_batches)
    model.add_callback("on_train_batch_end", count_batches)
    model.add_callback("on_train_batch_end", checkpoint_every(args.ckpt_every))
    model.train(
        data=str(data),
        epochs=args.epochs,
        imgsz=args.imgsz,
        batch=args.batch,
        device=args.device or pick_device(),
        cache="ram",
        close_mosaic=5,   # last epochs on plain frames, closer to what it sees live
        patience=8,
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
