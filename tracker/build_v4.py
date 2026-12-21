"""Build datasets/bot_v4 from the cleaned labels (relabel.py).

    python build_v4.py            # after relabel.py; screenshots come from add_screens.py's files

Training pictures: every frame the opinions agree on, with or without players (many without are
ones where the model used to box a button, an ice wall or an item, which is what it must unlearn),
each one's middle as the app's zoom pass sees it, and the phone screenshots. Check pictures: the
four matches kept out of training, without the frames that hold an unclear box.
"""

import argparse
import json
import os
import random
import shutil

import cv2

from autolabel_v3 import ZOOM_BOX, ZOOM_NEG_SHARE, zoom_rows
from relabel import D, HERE

OUT = D / "bot_v4"


def yolo(rows):
    return [f"{c} {(x1 + x2) / 2:.6f} {(y1 + y2) / 2:.6f} {x2 - x1:.6f} {y2 - y1:.6f}" for c, x1, y1, x2, y2, _ in rows]


def put(part, name, src, rows):
    dst = OUT / "images" / part / f"{name}.jpg"
    if isinstance(src, (str, os.PathLike)):
        dst.hardlink_to(src)
    else:
        cv2.imwrite(str(dst), src, [cv2.IMWRITE_JPEG_QUALITY, 92])
    (OUT / "labels" / part / f"{name}.txt").write_text("".join(r + "\n" for r in rows))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--labels", default=str(D / "labels_clean.json"))
    args = ap.parse_args()
    shutil.rmtree(OUT, ignore_errors=True)
    for part in ("train", "val"):
        (OUT / "images" / part).mkdir(parents=True)
        (OUT / "labels" / part).mkdir(parents=True)
    rng, n = random.Random(1), dict(players=0, empty=0, zoom=0, val=0, bodies=0, heads=0)
    labels = json.load(open(args.labels))
    with_players = sum(bool(v["rows"]) for k, v in labels.items() if "val2" not in k and not v["unsure"])
    empty = sum(not v["rows"] for k, v in labels.items() if "val2" not in k and not v["unsure"])
    for img, v in sorted(labels.items()):
        if v["unsure"]:
            continue
        name, rows = os.path.basename(img)[:-4], yolo(v["rows"])
        if "val2" in img:
            put("val", name, D / img, rows)
            n["val"] += 1
            continue
        put("train", name, D / img, rows)
        n["players" if rows else "empty"] += 1
        z = zoom_rows(rows)
        if z or rng.random() < ZOOM_NEG_SHARE * with_players / max(empty, 1):
            im = cv2.imread(str(D / img))
            H, W = im.shape[:2]
            x1, y1, x2, y2 = ZOOM_BOX
            put("train", name + "_zoom", im[int(y1 * H):int(y2 * H), int(x1 * W):int(x2 * W)], z)
            n["zoom"] += 1
    screens = sorted((D / "bot_v3" / "images" / "train").glob("screen_*.jpg"))
    for f in screens:
        put("train", f.stem, f, (D / "bot_v3" / "labels" / "train" / f"{f.stem}.txt").read_text().split("\n")[:-1])
    for p in (OUT / "labels" / "train").glob("*.txt"):
        t = p.read_text().splitlines()
        n["bodies"] += sum(r[0] == "0" for r in t)
        n["heads"] += sum(r[0] == "1" for r in t)
    (HERE / "data_v4.yaml").write_text(f"path: {OUT}\ntrain: images/train\nval: images/val\n"
                                       "names: {0: enemy_body, 1: enemy_head}\n")
    print(n, "screenshot pictures:", len(screens), "total:", len(list((OUT / "images" / "train").glob("*.jpg"))))


if __name__ == "__main__":
    main()
