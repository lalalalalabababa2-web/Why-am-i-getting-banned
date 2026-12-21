"""Fine-tune YOLO11n on gameplay frames to find enemy heads and bodies.

    python autolabel.py && python autolabel_v3.py   # v3 data
    python train.py                  # v3: from v2's weights at 640 px; GPU if there is one, else CPU
    python train.py --data data_v2.yaml --name bot_head_v2 --imgsz 416 --model yolo11n.pt   # v2
    python train.py --data data.yaml --name bot_head_v1 --imgsz 416 --model yolo11n.pt      # v1

Writes a checkpoint every --ckpt-every training images to runs/<name>/checkpoints/
(img_000512.pt, img_001024.pt, ... and latest.pt), plus Ultralytics' own best.pt and
last.pt at each epoch end. The best one is copied to weights/<name>.pt at the end.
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
    ap.add_argument("--imgsz", type=int, default=640,
                    help="v3: 640, so far-away players keep their pixels (v2 used 416)")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--ckpt-every", type=int, default=500, help="training images per checkpoint")
    ap.add_argument("--model", default=str(HERE / "weights" / "bot_head_v2.pt"),
                    help="starting weights: v2, or yolo11n.pt to start from Ultralytics' COCO model")
    ap.add_argument("--device", default=None)
    ap.add_argument("--data", default=str(HERE / "data_v3.yaml"),
                    help="data_v3.yaml (autolabel_v3.py), data_v2.yaml (autolabel.py) or data.yaml (get_data.py)")
    ap.add_argument("--name", default="bot_head_v3", help="run folder under runs/")
    ap.add_argument("--cache", default="disk",
                    help="disk: decoded frames saved beside the images (v3's 10,000 frames at 640 "
                         "need about 7 GB, too much for RAM next to everything else); ram; or none")
    ap.add_argument("--patience", type=int, default=10, help="stop after this many epochs without a better score")
    ap.add_argument("--lr0", type=float, default=0.003,
                    help="starting learning rate. Going on from v2, Ultralytics' usual 0.01 pulled the "
                         "model away from what it knew (its score fell for 3 epochs)")
    ap.add_argument("--optimizer", default="SGD",
                    help="SGD keeps --lr0; Ultralytics' 'auto' picks its own rate and ignores --lr0")
    ap.add_argument("--warmup", type=float, default=0.0,
                    help="warm-up epochs. Going on from trained weights none is best: the warm-up starts "
                         "the biases at a rate of 0.1, which knocked the Fast model's confidence off")
    ap.add_argument("--overlay-aug", type=float, default=0.5,
                    help="share of training pictures that get the app's own boxes drawn on them "
                         "(overlay_aug.py): the phone's screen capture sees them, so the model must too")
    ap.add_argument("--resume", action="store_true",
                    help="go on with runs/<name> from its last finished epoch (after a crash or restart)")
    args = ap.parse_args()

    data = Path(args.data)
    if not data.exists():
        raise SystemExit(f"{data} is missing: run autolabel_v3.py (or autolabel.py, get_data.py)")

    import overlay_aug
    overlay_aug.install(args.overlay_aug)

    last = HERE / "runs" / args.name / "weights" / "last.pt"
    model = YOLO(str(last) if args.resume else args.model)
    model.add_callback("on_train_epoch_start", reset_batches)
    model.add_callback("on_train_batch_end", count_batches)
    model.add_callback("on_train_batch_end", checkpoint_every(args.ckpt_every))
    if args.resume:
        model.train(resume=True)
    else:
        model.train(
            data=str(data),
            epochs=args.epochs,
            imgsz=args.imgsz,
            batch=args.batch,
            device=args.device or pick_device(),
            cache=False if args.cache == "none" else args.cache,
            close_mosaic=5,   # last epochs on plain frames, closer to what it sees live
            optimizer=args.optimizer,
            lr0=args.lr0,
            lrf=0.1,          # ends at a tenth of lr0
            warmup_epochs=args.warmup,
            patience=args.patience,
            project=str(HERE / "runs"),
            name=args.name,
            exist_ok=True,
        )

    best = HERE / "runs" / args.name / "weights" / "best.pt"
    (HERE / "weights").mkdir(exist_ok=True)
    # Named after the run, so training another model never overwrites the app's Fast weights.
    out = HERE / "weights" / f"{args.name}.pt"
    shutil.copy(best, out)
    print(f"saved {out}")


if __name__ == "__main__":
    main()
