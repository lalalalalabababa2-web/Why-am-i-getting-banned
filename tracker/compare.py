"""Score two exported app models the way the app runs them, on the held-out matches.

    python compare.py OLD.onnx NEW.onnx                       # v2 app vs the current app
    python compare.py OLD.onnx NEW.onnx --new-zoom --new-self   # with the app's zoom and self filter

Each model is run like the Android app runs it: the frame letterboxed into the model's own input
size, boxes over --conf, per-class NMS. Reports, for bodies and heads:

- found: the share of labeled enemies it boxes (IoU 0.5 or more);
- right: the share of its boxes that are a labeled enemy;
- far found: "found" for enemies under 12% of the frame tall;
- boxes on you: boxes in the spot and size of your own character (SelfFilter's zone). The labels
  leave that spot empty, and a check of 20 such boxes found about 17 were the player or junk;
- ms: model time per frame on this computer's CPU (4 threads). The app runs one pass a frame,
  the zoom pass in place of every third full pass. A phone is slower, but the ratio holds roughly.

With zoom on, a frame's boxes here are the full pass's and the zoom pass's together: what the
tracker shows, since it keeps each box through the frames between its passes.
"""

import argparse
import glob
import time
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort

HERE = Path(__file__).resolve().parent
ZOOM = (0.2, 0.15, 0.7, 0.65)  # TrackerService.kt's zoom region
FAR_H = 0.12


def self_body(cx, cy, w, h):
    """SelfFilter.isSelfBody, in frame fractions."""
    off = abs(cx - SELF_X)
    upright = off <= 0.055 and 0.52 <= cy <= 0.85 and h >= 0.30
    lying = off <= 0.12 and cy >= 0.70 and w >= 0.12 and 0.08 <= h <= 0.30
    return upright or lying


def self_head(cx, cy, w, h):
    return abs(cx - SELF_X) <= 0.035 and 0.40 <= cy <= 0.58 and h >= 0.05


SELF_X = 0.445  # the player's own character's center, as a share of the screen width


def iou(a, b):
    iw = min(a[2], b[2]) - max(a[0], b[0])
    ih = min(a[3], b[3]) - max(a[1], b[1])
    if iw <= 0 or ih <= 0:
        return 0.0
    i = iw * ih
    return i / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - i)


class AppModel:
    def __init__(self, path, conf, zoom, selffilter):
        so = ort.SessionOptions()
        so.intra_op_num_threads = 4
        self.s = ort.InferenceSession(str(path), so, providers=["CPUExecutionProvider"])
        self.name = self.s.get_inputs()[0].name
        _, _, self.H, self.W = self.s.get_inputs()[0].shape
        self.conf, self.zoom, self.selffilter = conf, zoom, selffilter
        self.ms = []

    def run(self, img, region):
        x0, y0, x1, y1 = region
        crop = img[y0:y1, x0:x1]
        h, w = crop.shape[:2]
        s = min(self.W / w, self.H / h)
        nw, nh = round(w * s), round(h * s)
        lb = np.full((self.H, self.W, 3), 114, np.uint8)
        px, py = (self.W - nw) / 2, (self.H - nh) / 2
        lb[int(py):int(py) + nh, int(px):int(px) + nw] = cv2.resize(crop, (nw, nh), interpolation=cv2.INTER_LINEAR)
        x = np.ascontiguousarray(lb[:, :, ::-1].transpose(2, 0, 1)[None].astype(np.float32) / 255)
        t = time.perf_counter()
        o = self.s.run(None, {self.name: x})[0][0]
        self.ms.append((time.perf_counter() - t) * 1000)
        sc = o[4:6]
        c, k = sc.max(0), sc.argmax(0)
        dets = []
        for i in np.where(c >= self.conf)[0]:
            cx, cy, bw, bh = o[0:4, i]
            dets.append((int(k[i]), float(c[i]), [x0 + (cx - bw / 2 - int(px)) / s, y0 + (cy - bh / 2 - int(py)) / s,
                                                  x0 + (cx + bw / 2 - int(px)) / s, y0 + (cy + bh / 2 - int(py)) / s]))
        return dets

    def detect(self, img):
        H, W = img.shape[:2]
        dets = self.run(img, (0, 0, W, H))
        if self.zoom:
            z = (int(ZOOM[0] * W), int(ZOOM[1] * H), int(ZOOM[2] * W), int(ZOOM[3] * H))
            m = 3 * W / 1280  # TrackerService's 3 px margin, in this frame's pixels
            dets += [d for d in self.run(img, z)
                     if d[2][0] > z[0] + m and d[2][2] < z[2] - m and d[2][1] > z[1] + m and d[2][3] < z[3] - m]
        dets.sort(key=lambda d: -d[1])
        kept = []
        for d in dets:
            if all(not (q[0] == d[0] and iou(q[2], d[2]) > 0.45) for q in kept):
                kept.append(d)
        return kept

    def filtered(self, dets, W, H):
        frac = lambda b: ((b[0] + b[2]) / 2 / W, (b[1] + b[3]) / 2 / H, (b[2] - b[0]) / W, (b[3] - b[1]) / H)
        selfb = [d[2] for d in dets if d[0] == 0 and self_body(*frac(d[2]))]
        if not self.selffilter:
            return dets, selfb
        keep = []
        for d in dets:
            if d[0] == 0 and d[2] in selfb:
                continue
            if d[0] == 1:
                cx, cy = (d[2][0] + d[2][2]) / 2, (d[2][1] + d[2][3]) / 2
                if any(b[0] <= cx <= b[2] and b[1] <= cy <= b[1] + (b[3] - b[1]) * 0.3 for b in selfb):
                    continue
                if self_head(*frac(d[2])):
                    continue
            keep.append(d)
        return keep, selfb


def labels(img_path, W, H):
    lab = Path(str(img_path).replace("/images/", "/labels/")).with_suffix(".txt")
    out = []
    for line in lab.read_text().splitlines():
        c, x, y, w, h = line.split()[:5]
        x, y, w, h = float(x), float(y), float(w), float(h)
        out.append((int(c), [(x - w / 2) * W, (y - h / 2) * H, (x + w / 2) * W, (y + h / 2) * H], h))
    return out


def score(model, files):
    st = {c: dict(tp=0, fp=0, fn=0, far_tp=0, far_n=0) for c in (0, 1)}
    on_you = 0
    for f in files:
        img = cv2.imread(f)
        H, W = img.shape[:2]
        dets = model.detect(img)
        dets, selfb = model.filtered(dets, W, H)
        on_you += len(selfb) if not model.selffilter else 0
        if model.selffilter:  # what is left in the zone after the filter (nothing, by design)
            on_you += sum(1 for d in dets if d[0] == 0 and self_body(
                (d[2][0] + d[2][2]) / 2 / W, (d[2][1] + d[2][3]) / 2 / H, (d[2][2] - d[2][0]) / W, (d[2][3] - d[2][1]) / H))
        gt = labels(f, W, H)
        used = set()
        for c, p, b in dets:
            cand = [j for j, (gc, gb, _) in enumerate(gt) if gc == c and j not in used and iou(gb, b) >= 0.5]
            if cand:
                j = max(cand, key=lambda j: iou(gt[j][1], b))
                used.add(j)
                st[c]["tp"] += 1
            else:
                st[c]["fp"] += 1
        for j, (gc, gb, gh) in enumerate(gt):
            far = gc == 0 and gh < FAR_H or gc == 1 and any(
                g2c == 0 and g2h < FAR_H and g2b[0] <= (gb[0] + gb[2]) / 2 <= g2b[2] and g2b[1] <= (gb[1] + gb[3]) / 2 <= g2b[3]
                for g2c, g2b, g2h in gt)
            st[gc]["far_n"] += far
            if j in used:
                st[gc]["far_tp"] += far
            else:
                st[gc]["fn"] += 1
    return st, on_you


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("old")
    ap.add_argument("new")
    ap.add_argument("--val", default=str(HERE / "datasets" / "bot_v3" / "images" / "val" / "*.jpg"))
    ap.add_argument("--conf", type=float, default=0.3)
    ap.add_argument("--old-conf", type=float, default=0.4, help="the v2 app's default")
    ap.add_argument("--new-zoom", action="store_true")
    ap.add_argument("--new-self", action="store_true")
    args = ap.parse_args()

    files = sorted(glob.glob(args.val))
    print(f"{len(files)} held-out frames")
    rows = []
    for label, path, conf, zoom, sf in (("old", args.old, args.old_conf, False, False),
                                        ("new", args.new, args.conf, args.new_zoom, args.new_self)):
        m = AppModel(path, conf, zoom, sf)
        st, on_you = score(m, files)
        ms = float(np.median(m.ms))
        rows.append((label, st, on_you, ms, m))
        b, h = st[0], st[1]
        pr = lambda s: s["tp"] / max(s["tp"] + s["fp"], 1)
        rc = lambda s: s["tp"] / max(s["tp"] + s["fn"], 1)
        far = lambda s: s["far_tp"] / max(s["far_n"], 1)
        print(f"{label} ({Path(path).name}, {m.W}x{m.H}, conf {conf}{', zoom' if zoom else ''}{', self filter' if sf else ''}):")
        print(f"  bodies found {rc(b):.1%}  right {pr(b):.1%}  far found {far(b):.1%} of {b['far_n']}")
        print(f"  heads  found {rc(h):.1%}  right {pr(h):.1%}  far found {far(h):.1%} of {h['far_n']}")
        print(f"  boxes on you {on_you}   model time {ms:.1f} ms per frame (the app runs one pass a frame)")


if __name__ == "__main__":
    main()
