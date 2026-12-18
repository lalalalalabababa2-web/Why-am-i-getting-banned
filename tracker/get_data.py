"""Download the Free Fire match-frame dataset and write data.yaml for training.

Source: huggingface.co/datasets/amer224/freefire-realgame-ds (ff-dataset-v2.tar.gz)
About 8,200 frames at 640x360 cut from 17 YouTube matches, YOLO-format labels:
  0 enemy_body, 1 enemy_head
The head boxes in this set are the top slice of each body box, so they cover
head plus shoulders rather than the head alone.

86% of the original "enemy" boxes are the player's own character: Free Fire's
third-person camera keeps it at the same spot every frame (center x 0.39-0.47,
center y 0.56-0.75, 25-56% of the frame tall). Those boxes, and the head box
inside each, are dropped here. The frames stay in, with the player unlabeled,
so the model learns not to box you.
Boxes over 60% of the frame tall or 40% wide are dropped too: gloo walls,
parachutes, results-screen lineups and the player's own scoped close-up.
"""

import random
import shutil
import tarfile
import urllib.request
from pathlib import Path

URL = ("https://huggingface.co/datasets/amer224/freefire-realgame-ds/"
       "resolve/main/ff-dataset-v2.tar.gz")
HERE = Path(__file__).resolve().parent
DATA = HERE / "datasets"
ROOT = DATA / "freefire"
NEGATIVES = 2000  # enemy-free training frames to keep


def is_own_character(x, y, w, h):
    return 0.38 <= x <= 0.48 and 0.54 <= y <= 0.78 and h >= 0.22


def is_junk(x, y, w, h):
    return h > 0.6 or w > 0.4


def drop_own_character(labels_dir):
    """Rewrite YOLO label files without the player's own body and head boxes."""
    kept = dropped = 0
    for p in labels_dir.glob("*.txt"):
        rows = [l.split() for l in p.read_text().splitlines() if l.strip()]
        boxes = [(int(r[0]), *map(float, r[1:5])) for r in rows]
        own = [b for b in boxes if b[0] == 0 and (is_own_character(*b[1:]) or is_junk(*b[1:]))]

        def head_of_own(b):
            # A head box belongs to a body if its center is inside the body's top 40%.
            return b[0] == 1 and any(
                abs(b[1] - o[1]) <= o[3] / 2 and o[2] - o[4] / 2 <= b[2] <= o[2] - o[4] / 10
                for o in own)

        keep = [b for b in boxes if b not in own and not head_of_own(b)]
        dropped += len(boxes) - len(keep)
        kept += len(keep)
        p.write_text("".join(f"{c} {x:.6f} {y:.6f} {w:.6f} {h:.6f}\n" for c, x, y, w, h in keep))
    return kept, dropped


def main():
    DATA.mkdir(exist_ok=True)
    archive = DATA / "ff-dataset-v2.tar.gz"
    if not archive.exists():
        print(f"downloading {URL} (106 MB)")
        tmp = archive.with_suffix(".part")
        with urllib.request.urlopen(URL) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f, 1 << 20)
        tmp.rename(archive)

    if not (ROOT / "images" / "train").is_dir():
        print("extracting")
        with tarfile.open(archive) as t:
            t.extractall(DATA, filter="data")  # archive holds dataset/...
        shutil.rmtree(ROOT, ignore_errors=True)
        (DATA / "dataset").rename(ROOT)
        for split in ("train", "val"):
            kept, dropped = drop_own_character(ROOT / "labels" / split)
            print(f"{split}: dropped {dropped} own-character/junk boxes, kept {kept} enemy boxes")
    # Stale caches from the uploader's machine point at their paths.
    for c in (ROOT / "labels").glob("*.cache"):
        c.unlink()

    # Every frame with an enemy, plus a fixed sample of enemy-free frames (mostly the
    # player alone) so the model learns to leave the player unboxed. Using all ~6,000
    # enemy-free frames would triple the time per epoch for little gain.
    with_enemy, without = [], []
    for img in sorted((ROOT / "images" / "train").glob("*.jpg")):
        lab = ROOT / "labels" / "train" / (img.stem + ".txt")
        (with_enemy if lab.exists() and lab.read_text().strip() else without).append(img)
    random.Random(0).shuffle(without)
    train = with_enemy + without[:NEGATIVES]
    (HERE / "train_list.txt").write_text("".join(f"{p}\n" for p in train))

    yaml = HERE / "data.yaml"
    yaml.write_text(
        f"path: {ROOT}\n"
        f"train: {HERE / 'train_list.txt'}\n"
        "val: images/val\n"
        "names: {0: enemy_body, 1: enemy_head}\n")
    n_val = len(list((ROOT / "images" / "val").glob("*.jpg")))
    print(f"ready: {len(train)} train ({len(with_enemy)} with enemies, "
          f"{min(NEGATIVES, len(without))} without), {n_val} val -> {yaml}")


if __name__ == "__main__":
    main()
