"""Score models on the check set with its cleaned labels (relabel.py, label_review.json).

    python score.py weights/bot_head_v2.pt weights/bot_head_v3.pt [--imgsz 480] [--save-extra e.json]

1,260 frames from the four matches kept out of training. Unclear boxes (an arm at the screen's
edge, a player behind a menu) and boxes where the player's own character stands, which the app
filters out itself (SelfFilter.kt), count neither for nor against a model. "found" and "wrong" are at
the app's default setting, 30% sure.
"""

import argparse
import json
from pathlib import Path

import numpy as np
from ultralytics import YOLO

from autolabel import is_own_character, is_own_closeup
from autolabel_v3 import iou

HERE = Path(__file__).resolve().parent
D = HERE / "datasets"


def inside(a, b):
    """Share of box a that lies in box b."""
    iw, ih = min(a[2], b[2]) - max(a[0], b[0]), min(a[3], b[3]) - max(a[1], b[1])
    return max(iw, 0) * max(ih, 0) / max((a[2] - a[0]) * (a[3] - a[1]), 1e-9)


def own(b):
    cx, cy, w, h = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b[2] - b[0], b[3] - b[1]
    return is_own_character(cx, cy, w, h) or is_own_closeup(cx, cy, w, h)


def average_precision(hits, total):
    hits = sorted(hits, reverse=True)
    tp = np.cumsum([h for _, h in hits])
    precision = tp / np.arange(1, len(hits) + 1)
    precision = np.maximum.accumulate(precision[::-1])[::-1]
    recall = tp / total
    return float(np.interp(np.linspace(0, 1, 101), np.r_[0, recall, 1], np.r_[1, precision, 0]).mean())


def score(weights, truth, imgsz):
    model = YOLO(weights)
    files = sorted(truth)
    hits, total, found, wrong, extra = {0: [], 1: []}, {0: 0, 1: 0}, {0: 0, 1: 0}, {0: 0, 1: 0}, []
    for k in range(0, len(files), 16):
        part = files[k:k + 16]
        for f, r in zip(part, model.predict([str(D / p) for p in part], imgsz=imgsz, conf=0.01,
                                            device="cpu", verbose=False)):
            t = truth[f]
            skip = [u[:4] for u in t["unsure"]]
            dets = sorted(zip(r.boxes.conf.tolist(), r.boxes.cls.int().tolist(), r.boxes.xyxyn.tolist()), reverse=True)
            skip += [box for _, cls, box in dets if cls == 0 and own(box)]
            for c in (0, 1):
                gt = [x[1:5] for x in t["rows"] if x[0] == c]
                total[c] += len(gt)
                used = set()
                for conf, cls, box in dets:
                    if cls != c:
                        continue
                    free = [(iou(box, g), j) for j, g in enumerate(gt) if j not in used]
                    q, j = max(free, default=(0, -1))
                    if q >= 0.5:
                        used.add(j)
                        hits[c].append((conf, 1))
                        found[c] += conf >= 0.3
                    elif not any(iou(box, s) > 0.4 or inside(box, s) > 0.7 for s in skip):
                        hits[c].append((conf, 0))
                        wrong[c] += conf >= 0.3
                        if conf >= 0.3 and c == 0:
                            extra.append([f, box, [0, 0, conf, 0]])
    ap = {c: average_precision(hits[c], total[c]) for c in (0, 1)}
    print(f"{Path(weights).stem} @{imgsz}: AP50 {np.mean(list(ap.values())):.3f} | bodies {ap[0]:.3f}, "
          f"found {found[0]}/{total[0]} ({found[0] / total[0]:.0%}), wrong {wrong[0]} | heads {ap[1]:.3f}, "
          f"found {found[1]}/{total[1]} ({found[1] / total[1]:.0%}), wrong {wrong[1]}", flush=True)
    return extra


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("weights", nargs="+")
    ap.add_argument("--imgsz", type=int, default=480)
    ap.add_argument("--save-extra", help="write the wrong body boxes here, to look at")
    args = ap.parse_args()
    truth = {k: v for k, v in json.load(open(D / "labels_clean.json")).items() if "val2" in k}
    extra = [e for w in args.weights for e in score(w, truth, args.imgsz)]
    if args.save_extra:
        json.dump(extra, open(args.save_extra, "w"))


if __name__ == "__main__":
    main()
