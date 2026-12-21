"""Add your own phone screenshots to the v3 training set, labeled by the teacher.

    python add_screens.py <folder with screenshots>   # after autolabel_v3.py (its split() wipes them)

Your screenshots show exactly what the app sees: your phone's resolution, your HUD, your
character, and the app's own boxes drawn on top (the screen capture includes the overlay).
So they teach the model the things it gets wrong on your phone:

- Enemies are labeled by the teacher (YOLO11x-pose) on the whole frame and on two zoomed
  tiles, plus any enemy the Accurate model is sure of that the teacher missed. A teacher box
  it was less sure of (0.25 to 0.45) is kept only when the Accurate model agrees.
- Your own character, the minimap, the sprint button and the screenshot tool's thumbnail are
  never labeled, so the model learns that they are not enemies.
- Each screenshot is added whole, twice, and as the two zoomed halves the app's zoom pass
  looks at, so these few pictures carry real weight among the 6,000 others.
"""

import sys
from pathlib import Path

import cv2
import numpy as np

import autolabel as v2
from autolabel_v3 import V3, iou

TEACHER_TILES = [(0.0, 0.12, 0.52, 0.66), (0.48, 0.12, 1.0, 0.66)]
ZOOMS = {"zl": (0.06, 0.14, 0.54, 0.60), "zr": (0.46, 0.14, 0.94, 0.60)}  # the app's zoom pass
SURE, MAYBE = 0.45, 0.25
COPIES = 2


def not_enemy(cx, cy, w, h):
    minimap = cx < 0.17 and cy < 0.32
    thumbnail = cx < 0.23 and cy > 0.78  # the phone's screenshot preview, bottom left
    sprint = cx < 0.20 and 0.30 < cy < 0.60 and h < 0.20  # the running-man button
    return minimap or thumbnail or sprint or v2.is_own_closeup(cx, cy, w, h)


def teacher_people(teacher, img):
    H, W = img.shape[:2]

    def run(part, x0, y0, imgsz):
        r = teacher.predict(part, imgsz=imgsz, conf=MAYBE, classes=[0], device="cpu", verbose=False)[0]
        if r.boxes is None or not len(r.boxes):
            return []
        out = []
        for b, c, kp in zip(r.boxes.xyxy.cpu().numpy(), r.boxes.conf.cpu().numpy(),
                            r.keypoints.data.cpu().numpy()):
            kp = kp.copy()
            kp[:, 0] += x0
            kp[:, 1] += y0
            body = b + np.array([x0, y0, x0, y0])
            out.append((float(c), body, v2.head_box(kp, body)))
        return out

    found = run(img, 0, 0, 1280)
    for tx1, ty1, tx2, ty2 in TEACHER_TILES:
        x0, y0, x1, y1 = int(tx1 * W), int(ty1 * H), int(tx2 * W), int(ty2 * H)
        found += [f for f in run(img[y0:y1, x0:x1], x0, y0, 960) if (f[1][3] - f[1][1]) / H < 0.25]
    found.sort(key=lambda f: -f[0])
    kept = []
    for f in found:
        if not any(iou(f[1], k[1]) > 0.45 for k in kept):
            kept.append(f)
    return kept


def boxes_of(acc, img):
    """The Accurate model's bodies and heads, as (conf, xyxy) in pixels."""
    r = acc.predict(img, imgsz=1280, conf=MAYBE, device="cpu", verbose=False)[0]
    bodies, heads = [], []
    for b, k, c in zip(r.boxes.xyxy.cpu().numpy(), r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy()):
        (bodies if int(k) == 0 else heads).append((float(c), b))
    return bodies, heads


def own_boxes(people, W, H):
    """Your character in this frame: the teacher's big boxes at the third-person camera's spot.
    The teacher often adds a second box on just your upper body, so everything mostly inside
    these goes too."""
    own = []
    for _, (x1, y1, x2, y2), _ in people:
        cx, cy, w, h = (x1 + x2) / 2 / W, (y1 + y2) / 2 / H, (x2 - x1) / W, (y2 - y1) / H
        full = 0.30 <= cx <= 0.60 and h >= 0.30 and y2 / H >= 0.85
        upper = 0.40 <= cx <= 0.47 and 0.48 <= cy <= 0.70 and h >= 0.15  # cut off by the HUD
        if v2.is_own_closeup(cx, cy, w, h) or full or upper:
            own.append((x1, y1, x2, y2))
    return own


def inside(box, other):
    iw = min(box[2], other[2]) - max(box[0], other[0])
    ih = min(box[3], other[3]) - max(box[1], other[1])
    return max(iw, 0) * max(ih, 0) / max((box[2] - box[0]) * (box[3] - box[1]), 1e-6)


def label(teacher, acc, img):
    """Rows 'cls x1 y1 x2 y2' in pixels."""
    H, W = img.shape[:2]
    people = teacher_people(teacher, img)
    acc_bodies, acc_heads = boxes_of(acc, img)
    own = own_boxes(people, W, H)
    rows, bodies = [], []

    def add(body, head):
        x1, y1, x2, y2 = body
        if not_enemy((x1 + x2) / 2 / W, (y1 + y2) / 2 / H, (x2 - x1) / W, (y2 - y1) / H):
            return
        # An enemy just behind you overlaps your box a little; your own upper-body box is all in it.
        if any(inside(body, o) > 0.8 for o in own) or any(inside(body, b) > 0.7 for b in bodies):
            return
        bodies.append(body)
        rows.append((0, *body))
        if head is not None:
            rows.append((1, *head))

    for conf, body, head in people:
        if conf >= SURE or any(iou(body, b) > 0.4 for _, b in acc_bodies):
            add(body, head)
    for conf, body in acc_bodies:
        if conf >= 0.4 and not any(iou(body, b) > 0.3 for b in bodies + [p[1] for p in people]):
            heads = [h for c, h in acc_heads if c >= 0.3 and body[0] <= (h[0] + h[2]) / 2 <= body[2]
                     and body[1] <= (h[1] + h[3]) / 2 <= body[1] + (body[3] - body[1]) / 3]
            add(body, max(heads, key=lambda h: h[3] - h[1]) if heads else None)
    return rows


def write(img, rows, crop, stem, images, labels):
    H, W = img.shape[:2]
    x0, y0, x1, y1 = int(crop[0] * W), int(crop[1] * H), int(crop[2] * W), int(crop[3] * H)
    part = img[y0:y1, x0:x1]
    h, w = part.shape[:2]
    out = []
    for k, bx1, by1, bx2, by2 in rows:
        cx1, cy1, cx2, cy2 = max(bx1, x0), max(by1, y0), min(bx2, x1), min(by2, y1)
        if cx2 <= cx1 or cy2 <= cy1 or (cx2 - cx1) * (cy2 - cy1) < 0.6 * (bx2 - bx1) * (by2 - by1):
            continue
        out.append(f"{k} {((cx1 + cx2) / 2 - x0) / w:.6f} {((cy1 + cy2) / 2 - y0) / h:.6f} "
                   f"{(cx2 - cx1) / w:.6f} {(cy2 - cy1) / h:.6f}\n")
    cv2.imwrite(str(images / f"{stem}.jpg"), part, [cv2.IMWRITE_JPEG_QUALITY, 92])
    (labels / f"{stem}.txt").write_text("".join(out))
    return sum(1 for r in out if r.startswith("0 "))


def main():
    from ultralytics import YOLO

    src = Path(sys.argv[1])
    images, labels = V3 / "images" / "train", V3 / "labels" / "train"
    teacher = YOLO(v2.TEACHER)
    acc = YOLO(str(Path(__file__).resolve().parent / "weights" / "bot_head_s.pt"))
    shots = sorted(p for p in src.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png"))
    total = 0
    for p in shots:
        img = cv2.imread(str(p))
        if img is None or img.shape[1] < img.shape[0]:  # portrait pictures aren't gameplay
            continue
        rows = label(teacher, acc, img)
        tag = "screen_" + p.stem.split("-")[0]
        for c in range(COPIES):
            n = write(img, rows, (0, 0, 1, 1), f"{tag}_{c}", images, labels)
        for z, crop in ZOOMS.items():
            write(img, rows, crop, f"{tag}_{z}", images, labels)
        total += n
        print(f"{p.name}: {n} enemies", flush=True)
    print(f"added {len(shots)} screenshots ({total} enemies), {COPIES + len(ZOOMS)} pictures each")


if __name__ == "__main__":
    main()
