"""Clean up the labels: add players the auto-labeler missed, drop junk it boxed.

A look at the "mistakes" on the check set showed that most were the labels' own: real players
nobody had marked, and marked scoreboards, profile pictures and slivers at the screen's edge. The
training labels came from the same teacher, so they taught the model to ignore real players.

Four opinions on every frame decide together: the teacher at 960 px (the old labels), the teacher
again at 1280 px, the Fast model and the Accurate model. A player needs one sure teacher or two
opinions that agree. Whatever sits at the same spot of the screen through a match is a button or
the player's own character, and is dropped. A frame with a box they can't settle is left out. label_review.json holds about 4,300
boxes settled by eye (yes, no, skip), which win over the vote: the old labels and the models
trained on them agree on the same mistakes, so the vote alone lets those through.

    python relabel.py --teacher T.jsonl --fast F.jsonl --accurate A.jsonl   -> labels_clean/*.txt

Each line of the .jsonl files: [picture, boxes as 0-1 xyxy, confidences, keypoints or classes].
"""

import argparse
import collections
import glob
import json
import os
import re
from pathlib import Path

import cv2
import numpy as np
from PIL import Image

from autolabel import head_box, is_own_character, is_own_closeup
from autolabel_v3 import iou

HERE = Path(__file__).resolve().parent
D = HERE / "datasets"


def video_of(name):
    return re.sub(r"_\d{5}(_[a-z])?$", "", name) if not name.startswith("kg_") else "kg"


def load(path):
    return {r[0]: r for r in map(json.loads, open(path))}


def old_rows(img):
    """The old label file as (body boxes, head boxes)."""
    p = D / (img.replace("/images/", "/labels/")[:-4] + ".txt")
    bodies, heads = [], []
    for l in p.read_text().splitlines() if p.exists() else []:
        c, x, y, w, h = map(float, l.split()[:5])
        (heads if c else bodies).append((x - w / 2, y - h / 2, x + w / 2, y + h / 2))
    return bodies, heads


def best(box, boxes, confs, thr=0.45):
    """Confidence of the surest box that agrees with this one, 0 if none does."""
    return max([c for b, c in zip(boxes, confs) if iou(box, b) > thr], default=0.0)


def not_a_player(b):
    x1, y1, x2, y2 = b
    w, h, cx, cy = x2 - x1, y2 - y1, (x1 + x2) / 2, (y1 + y2) / 2
    sliver = (x1 < 0.004 or x2 > 0.996) and w < 0.18 * h  # an arm at the edge; half a player stays
    return sliver or h < 0.025 or is_own_character(cx, cy, w, h) or is_own_closeup(cx, cy, w, h)


ICON = (40, 56)


def patch(gray, b):
    H, W = gray.shape
    x1, y1, x2, y2 = int(b[0] * W), int(b[1] * H), int(np.ceil(b[2] * W)), int(np.ceil(b[3] * H))
    p = cv2.resize(gray[max(y1, 0):y2, max(x1, 0):x2], ICON, interpolation=cv2.INTER_AREA).astype(np.float32)
    return (p - p.mean()) / (p.std() + 1e-3)


def icon_templates(raw, spots):
    """The game's button figures (run, crouch, jump), averaged over a match so the scene behind
    them washes out. They come from the small spots away from the player's own body."""
    out = []
    for v, ss in spots.items():
        for s in ss:
            if not (s[3] - s[1] < 0.17 and (s[2] < 0.3 or s[0] > 0.8)):
                continue
            ps = [patch(cv2.imread(str(D / i), 0), c["box"]) for i, r in raw.items()
                  if video_of(os.path.basename(i)[:-4]) == v for c in r[0] if iou(c["box"], s) > 0.75][:60]
            m = np.mean(ps, axis=0)
            if len(ps) >= 8 and m.std() > 0.6:  # one steady figure, not whatever passed by
                out.append((m - m.mean()) / m.std())
    return out


def is_icon(img, b, templates, cache={}):
    if b[3] - b[1] > 0.2:
        return False
    if cache.get("img") != img:
        cache.update(img=img, gray=cv2.imread(str(D / img), 0))
    p = patch(cache["gray"], b)
    return max(float((p * t).mean()) for t in templates) > ICON_MATCH


ICON_MATCH = 0.6


def candidates(img, T, F, A):
    """Every box anyone drew in this frame, with each opinion's confidence."""
    old_b, old_h = old_rows(img)
    _, tb, tc, tk = T.get(img, (0, [], [], []))
    pick = lambda r, c: ([b for b, k in zip(r[1], r[3]) if k == c], [q for q, k in zip(r[2], r[3]) if k == c])
    fb, fc = pick(F[img], 0)
    ab, ac = pick(A[img], 0)
    pool = [(c + 1, tuple(b), k) for b, c, k in zip(tb, tc, tk)]  # the 1280 teacher's boxes fit best
    pool += [(0.99, tuple(b), None) for b in old_b]
    pool += [(c * 0.9, tuple(b), None) for b, c in zip(ab, ac)] + [(c * 0.8, tuple(b), None) for b, c in zip(fb, fc)]
    out = []
    for _, b, k in sorted(pool, key=lambda p: -p[0]):
        if any(iou(b, o["box"]) > 0.45 for o in out):
            continue
        out.append(dict(box=b, kp=k, old=best(b, old_b, [1] * len(old_b)), t=best(b, tb, tc),
                        f=best(b, fb, fc), a=best(b, ab, ac)))
    return out, old_h, pick(F[img], 1), pick(A[img], 1)


def verdict(c):
    """True: a player. False: not one. None: can't tell."""
    if not_a_player(c["box"]):
        return False
    votes = (c["t"] >= 0.25) + (c["old"] > 0) + (max(c["f"], c["a"]) >= 0.35)
    if c["t"] >= 0.6 or votes >= 2 or (c["f"] >= 0.4 and c["a"] >= 0.4):
        return True
    return None if max(c["t"], c["f"], c["a"], 0.45 * c["old"]) >= 0.4 else False


def head_for(c, old_h, fh, ah, W, H):
    b = c["box"]
    inside = lambda h: b[0] - 0.01 <= (h[0] + h[2]) / 2 <= b[2] + 0.01 and b[1] - 0.02 <= (h[1] + h[3]) / 2 <= b[3]
    if c["kp"] is not None:
        kp = np.array(c["kp"], dtype=float)
        hb = head_box(kp, (b[0] * W, b[1] * H, b[2] * W, b[3] * H))
        if hb:
            return hb[0] / W, hb[1] / H, hb[2] / W, hb[3] / H
    for h in old_h:
        if inside(h):
            return h
    for h, q in sorted(zip(*ah), key=lambda p: -p[1]):
        if inside(h) and q >= 0.35 and best(h, *fh, thr=0.3) >= 0.3:
            return tuple(h)
    return None


def static_spots(cands, share=0.03, least=8):
    """Per video: spots of the screen where a box keeps coming back over the whole match."""
    per = collections.defaultdict(list)
    frames = collections.Counter()
    for img, cs in cands.items():
        name = os.path.basename(img)[:-4]
        v = video_of(name)
        t = re.search(r"_(\d{5})", name)
        frames[v] += 1
        for c in cs:
            per[v].append((np.array(c["box"]), int(t.group(1)) if t else 0))
    spots = {}
    for v, bs in per.items():
        if v == "kg":  # single screenshots, no match to compare with
            continue
        B = np.array([b for b, _ in bs]); times = np.array([t for _, t in bs])
        need = max(least, share * frames[v])
        found = []
        for i in range(len(B)):
            b = B[i]
            if found and max(iou(b, s) for s in found) > 0.6:
                continue
            tol = 0.12 * np.array([b[2] - b[0], b[3] - b[1]] * 2) + 0.002
            near = np.all(np.abs(B - b) < tol, axis=1)
            if near.sum() < least:
                continue
            h, cx = b[3] - b[1], (b[0] + b[2]) / 2
            if h > 0.2 and not 0.28 <= cx <= 0.56:  # too big for a button, too far over for the player
                continue
            slots = len(set(times[near] // 10))  # 15-second slots: standing still isn't a button
            if slots >= max(5, need / 3) and near.sum() >= need:
                found.append(np.median(B[near], axis=0))
        spots[v] = found
    return spots


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--teacher", nargs="+", required=True)
    ap.add_argument("--fast", nargs="+", required=True)
    ap.add_argument("--accurate", nargs="+", required=True)
    ap.add_argument("--out", default=str(D / "labels_clean.json"))
    args = ap.parse_args()
    T, F, A = ({k: v for p in ps for k, v in load(p).items()} for ps in (args.teacher, args.fast, args.accurate))
    imgs = [i for i in F if i in A and i in T]
    raw = {i: candidates(i, T, F, A) for i in imgs}
    spots = static_spots({i: r[0] for i, r in raw.items()})
    print(sum(map(len, spots.values())), "fixed spots in", len(spots), "matches")
    icons = icon_templates(raw, spots)
    print(len(icons), "button icons learned")
    cv2.imwrite(str(HERE / "runs" / "icons.png"), np.hstack([np.clip(t * 50 + 128, 0, 255) for t in icons]))
    review = collections.defaultdict(list)
    for img, b, said in json.load(open(HERE / "label_review.json")):
        review[img].append((b, said))
    result, n = {}, collections.Counter()
    for i in imgs:
        cs, old_h, fh, ah = raw[i]
        st = spots.get(video_of(os.path.basename(i)[:-4]), [])
        rows, unsure = [], []
        for c in cs:
            v = False if any(iou(c["box"], s) > 0.6 for s in st) else verdict(c)
            said = next((w for b, w in review.get(i, []) if iou(c["box"], b) > 0.8), None)
            if said:  # checked by eye
                v = {"yes": True, "no": False, "skip": None}[said]
                n["by eye", said] += 1
            elif v is not False and is_icon(i, c["box"], icons):
                v = False
                n["icon", "caught"] += 1
            part = "val" if "val2" in i else "train"
            n[part, "same" if v and c["old"] else "added" if v else "dropped" if c["old"] and v is False else "unsure" if v is None else "junk"] += 1
            info = [round(c[k], 2) for k in ("old", "t", "f", "a")]
            if v:
                rows.append([0, *map(float, c["box"]), info])
                h = head_for(c, old_h, fh, ah, *Image.open(D / i).size)
                if h:
                    rows.append([1, *map(float, h), info])
            elif v is None:
                unsure.append([*map(float, c["box"]), info])
        for b, said in review.get(i, []):  # seen by eye, and not among the opinions' boxes
            if said == "skip" and not any(iou(b, c["box"]) > 0.8 for c in cs):
                unsure.append([*b, [0, 0, 0, 0]])
        dropped = [list(map(float, c["box"])) for c in cs if c["old"] and not any(iou(c["box"], r[1:5]) > 0.45 for r in rows if r[0] == 0)]
        result[i] = dict(rows=rows, unsure=unsure, dropped=dropped)
    json.dump(result, open(args.out, "w"))
    print(len(imgs), "frames;", {f"{a} {b}": c for (a, b), c in sorted(n.items())},
          "frames left out:", sum(bool(r["unsure"]) for k, r in result.items() if "val2" not in k))


if __name__ == "__main__":
    main()
