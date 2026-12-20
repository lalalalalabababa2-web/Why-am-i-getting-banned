"""Build the v3 dataset: v2's frames plus new pictures, labeled the same way.

    python autolabel.py        # v2 first: v3 reuses its videos, frames and labels
    python autolabel_v3.py     # then this; safe to stop and run again, it resumes

New in v3:

1. 1,000 Free Fire gameplay screenshots from the Kaggle dataset aditmagotra/gameplay-images
   (other matches, maps, vehicles, parachuting, scopes, an older HUD); near-copies dropped.
2. A tablet screen recording from the Kaggle dataset daoudbirouchi/ffree-firee, 4 frames a second.
3. Your own screen recordings, if you put any in datasets/ff_v3/raw/mine/ (4 frames a second):
   your phone's resolution and HUD.
4. Mined frames from the 17 training matches: one frame halfway between every two v2 frames
   (10,000 more), scanned by the v2 model in 0.02 s each. Only the ones where v2 sees anything,
   even at 15% sure, go to the slow teacher. That finds the enemies v2's frames skipped, and the
   things v2 boxes that aren't players: the teacher labels those frames empty, and the model
   learns from them not to box HUD icons, bushes and effects. These are all kept.

Kaggle downloads need a Kaggle account: set KAGGLE_USERNAME and KAGGLE_KEY (from
kaggle.com -> Settings -> API -> Create New Token).

The validation set is v2's four held-out matches, unchanged, so v2 and v3 scores compare.
"""

import argparse
import base64
import os
import random
import shutil
import subprocess
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import numpy as np

import autolabel as v2
from autolabel import DATA, HERE, VAL_VIDEOS, confident, label_frames, video_of

V3 = DATA / "ff_v3"
RAW = V3 / "raw"
FRAMES = V3 / "frames"
LABELS = V3 / "labels_all"
POOL = V3 / "pool"  # half-step frames before the v2 scan

KAGGLE_IMAGES = ("aditmagotra/gameplay-images", "Dataset/Free Fire/image_{}.png", 1000)
KAGGLE_VIDEOS = [("daoudbirouchi/ffree-firee", "ScreenRecording_08-19-2026 21-57-13_1.mp4", "rec1")]
SCAN_CONF = 0.15
STUDENT = HERE / "weights" / "ff_head_v2.pt"


def kaggle_get(dataset, name, dst):
    if dst.exists():
        return True
    url = f"https://www.kaggle.com/api/v1/datasets/download/{dataset}/{urllib.parse.quote(name, safe='')}"
    req = urllib.request.Request(url)
    if os.environ.get("KAGGLE_USERNAME") and os.environ.get("KAGGLE_KEY"):
        token = base64.b64encode(f"{os.environ['KAGGLE_USERNAME']}:{os.environ['KAGGLE_KEY']}".encode())
        req.add_header("Authorization", "Basic " + token.decode())
    tmp = dst.with_suffix(dst.suffix + ".part")
    try:
        with urllib.request.urlopen(req) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f)
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return False
        raise
    tmp.rename(dst)
    return True


def dhash(img):
    import cv2

    g = cv2.cvtColor(cv2.resize(img, (17, 16), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
    g = g.astype(np.int16)
    return (g[:, 1:] > g[:, :-1]).flatten()


def kaggle_images():
    import cv2

    dataset, pattern, count = KAGGLE_IMAGES
    raw = RAW / "kaggle_ff"
    raw.mkdir(parents=True, exist_ok=True)
    FRAMES.mkdir(parents=True, exist_ok=True)
    if (FRAMES / ".kaggle.done").exists():
        return
    for i in range(count):
        kaggle_get(dataset, pattern.format(i), raw / f"kg_{i}.png")
    files = sorted(raw.glob("kg_*.png"), key=lambda p: int(p.stem[3:]))
    kept, hashes = 0, []
    for f in files:
        img = cv2.imread(str(f))
        if img is None:
            continue
        h = dhash(img)
        if any((h != o).sum() <= 8 for o in hashes):  # a near-copy of one already kept
            continue
        hashes.append(h)
        cv2.imwrite(str(FRAMES / f"{f.stem}.jpg"), img, [cv2.IMWRITE_JPEG_QUALITY, 95])
        kept += 1
    (FRAMES / ".kaggle.done").touch()
    print(f"kaggle: {kept} of {len(files)} screenshots kept after dropping near-copies")


def kaggle_videos():
    raw = RAW / "phone"
    raw.mkdir(parents=True, exist_ok=True)
    FRAMES.mkdir(parents=True, exist_ok=True)
    for dataset, name, tag in KAGGLE_VIDEOS:
        done = FRAMES / f".phone_{tag}.done"
        if done.exists():
            continue
        src = raw / f"{tag}.mp4"
        kaggle_get(dataset, name, src)
        subprocess.run(["ffmpeg", "-loglevel", "error", "-nostdin", "-y", "-i", str(src),
                        "-vf", "fps=4,scale=960:-2", "-q:v", "3",
                        str(FRAMES / f"phone_{tag}_%05d.jpg")], check=True)
        done.touch()


def own_videos():
    """Your own screen recordings: put them in datasets/ff_v3/raw/mine/, 4 frames a second, at
    their full resolution so the tile pass can find far-away players in them."""
    mine = RAW / "mine"
    mine.mkdir(parents=True, exist_ok=True)
    for src in sorted(mine.glob("*.mp4")):
        tag = src.stem.replace("_", "-")
        done = FRAMES / f".mine_{tag}.done"
        if done.exists():
            continue
        subprocess.run(["ffmpeg", "-loglevel", "error", "-nostdin", "-y", "-i", str(src),
                        "-vf", "fps=4", "-q:v", "2",
                        str(FRAMES / f"mine_{tag}_%05d.jpg")], check=True)
        done.touch()


def mine_half_steps():
    """Frames halfway between v2's first-pass frames, kept where the v2 model sees anything."""
    from ultralytics import YOLO

    POOL.mkdir(parents=True, exist_ok=True)
    FRAMES.mkdir(parents=True, exist_ok=True)
    student = None
    for video in sorted(v2.VIDEOS.glob("*.mp4")):
        if video.stem in VAL_VIDEOS or (FRAMES / f".{video.stem}.mined").exists():
            continue
        print(f"mining {video.name}", flush=True)
        # v2 took frame k at (k - 0.5) * 1.5 s; starting 0.75 s later puts frame k at k * 1.5 s.
        subprocess.run(["ffmpeg", "-loglevel", "error", "-nostdin", "-y", "-ss", "0.75",
                        "-i", str(video), "-vf", f"fps=1/{v2.STEP},scale=960:-2", "-q:v", "3",
                        str(POOL / f"{video.stem}_%05d_h.jpg")], check=True)
        student = student or YOLO(str(STUDENT))
        pool = sorted(POOL.glob(f"{video.stem}_?????_h.jpg"))
        flagged = 0
        for f in pool:
            r = student.predict(str(f), imgsz=416, conf=SCAN_CONF, device="cpu", verbose=False)[0]
            if len(r.boxes):
                f.rename(FRAMES / f.name)
                flagged += 1
            else:
                f.unlink()
        print(f"  {flagged} of {len(pool)} frames flagged by v2", flush=True)
        (FRAMES / f".{video.stem}.mined").touch()


TILES = V3 / "labels_tile"
ZOOM = V3 / "zoom"
# Two overlapping tiles over the middle of the frame, where far-away players stand, in frame
# fractions (x1, y1, x2, y2). They stay clear of the HUD's stance buttons on both edges: little
# yellow figures that the teacher, zoomed in, takes for people.
TILE_BOXES = [(0.2, 0.08, 0.53, 0.66), (0.47, 0.08, 0.8, 0.66)]
TILE_IMGSZ = 640  # each tile is about 320 px of the frame, so the teacher sees it twice as big
TILE_CONF = 0.55  # zoomed in, the teacher is surer of real players than of junk
TILE_MAX_H = 0.2  # taller people are the full-frame pass's job; the tiles are for small ones
# The app's zoom pass looks at this part of the screen (TrackerService.kt).
ZOOM_BOX = (0.2, 0.15, 0.7, 0.65)
ZOOM_NEG_SHARE = 0.25  # zoomed views without enemies, per zoomed view with one


def frame_sets():
    """Every labeled frame by role, with the folders it lives in, using the merged labels."""
    where, pos, mined_neg, neg, val = {}, [], [], [], []
    for frames, labels in [(v2.FRAMES, v2.LABELS), (FRAMES, LABELS)]:
        for lab in sorted(labels.glob("*.txt")):
            where[lab.stem] = (frames, labels)
    for stem in sorted(where):
        has = bool(merged(stem, where))
        if video_of(stem) in VAL_VIDEOS:
            val.append(stem)
        elif has:
            pos.append(stem)
        elif stem.endswith("_h"):  # v2 boxed something here, and the teacher found no one
            # Not used for training: in a check of 16, about half held a real enemy the teacher
            # missed (far away, knocked, on a vehicle). As "no one here" they taught the model to
            # miss exactly those, and its score fell below v2's.
            mined_neg.append(stem)
        else:
            neg.append(stem)
    random.Random(0).shuffle(neg)
    return where, pos, mined_neg, neg, val


def neg_count(pos):
    return int(len(pos) * v2.NEG_PER_POS)


def tile_pass():
    """Labels far-away players in your own recordings: the teacher looks at two zoomed tiles of
    the middle of each frame, where a player 15 pixels tall becomes 30. Only people under a fifth
    of the frame tall and not cut by a tile's edge are kept from it.

    Only for your recordings: at a phone's full resolution, zoomed in, the teacher finds training
    ground bots 30 m away. The 720p match videos are too blurry for that, and a test on 24 of
    their frames found nobody new, just HUD icons."""
    import cv2
    from ultralytics import YOLO

    TILES.mkdir(parents=True, exist_ok=True)
    where, pos, mined_neg, neg, val = frame_sets()
    pool = neg
    todo = [s for s in pos + mined_neg + pool + val
            if s.startswith("mine_") and not (TILES / f"{s}.txt").exists()]
    print(f"tile pass: {len(todo)} frames to go", flush=True)
    teacher = None
    for i, stem in enumerate(todo, 1):
        teacher = teacher or YOLO(v2.TEACHER)
        img = cv2.imread(str(where[stem][0] / f"{stem}.jpg"))
        H, W = img.shape[:2]
        found = []  # (conf, body xyxy, head xyxy or None) in frame pixels
        for tx1, ty1, tx2, ty2 in TILE_BOXES:
            x0, y0, x1, y1 = int(tx1 * W), int(ty1 * H), int(tx2 * W), int(ty2 * H)
            r = teacher.predict(img[y0:y1, x0:x1], imgsz=TILE_IMGSZ, conf=TILE_CONF,
                                classes=[0], device="cpu", verbose=False)[0]
            if r.boxes is None or not len(r.boxes):
                continue
            for b, conf, kp in zip(r.boxes.xyxy.cpu().numpy(), r.boxes.conf.cpu().numpy(),
                                   r.keypoints.data.cpu().numpy()):
                m = 3
                cut = ((b[0] < m and x0 > 0) or (b[2] > x1 - x0 - m and x1 < W)
                       or b[1] < m or b[3] > y1 - y0 - m)
                if cut or (b[3] - b[1]) / H > TILE_MAX_H:
                    continue
                body = b + np.array([x0, y0, x0, y0])
                kp = kp.copy()
                kp[:, 0] += x0
                kp[:, 1] += y0
                found.append((float(conf), body, v2.head_box(kp, body)))
        found.sort(key=lambda f: -f[0])
        rows, kept = [], []
        for conf, body, head in found:
            if any(iou(body, k) > 0.5 for k in kept):  # the same person in both tiles
                continue
            kept.append(body)
            bx1, by1, bx2, by2 = body
            rows.append(f"0 {(bx1 + bx2) / 2 / W:.6f} {(by1 + by2) / 2 / H:.6f} "
                        f"{(bx2 - bx1) / W:.6f} {(by2 - by1) / H:.6f} {conf:.3f}")
            if head:
                hx1, hy1, hx2, hy2 = head
                rows.append(f"1 {(hx1 + hx2) / 2 / W:.6f} {(hy1 + hy2) / 2 / H:.6f} "
                            f"{(hx2 - hx1) / W:.6f} {(hy2 - hy1) / H:.6f} {conf:.3f}")
        (TILES / f"{stem}.txt").write_text("".join(r + "\n" for r in rows))
        if i % 200 == 0 or i == len(todo):
            print(f"tiled {i}/{len(todo)}", flush=True)


def iou(a, b):
    iw = min(a[2], b[2]) - max(a[0], b[0])
    ih = min(a[3], b[3]) - max(a[1], b[1])
    if iw <= 0 or ih <= 0:
        return 0.0
    inter = iw * ih
    return inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter)


def xyxy(row):
    _, x, y, w, h = row.split()[:5]
    x, y, w, h = float(x), float(y), float(w), float(h)
    return x - w / 2, y - h / 2, x + w / 2, y + h / 2


def merged(stem, where):
    """The full-frame pass's confident rows plus the tile pass's small players it missed."""
    rows = confident(where[stem][1] / f"{stem}.txt")
    tile = TILES / f"{stem}.txt"
    if not tile.exists():
        return rows
    bodies = [xyxy(r) for r in rows if r.startswith("0 ")]
    add, skip_head = [], False
    for r in confident(tile):
        if r.startswith("1 "):
            if not skip_head:
                add.append(r)
            continue
        b = xyxy(r)
        cx, cy = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
        skip_head = any(iou(b, o) > 0.3 or (o[0] <= cx <= o[2] and o[1] <= cy <= o[3]) for o in bodies)
        if not skip_head:
            add.append(r)
    return rows + add


def zoom_rows(rows):
    """Rows moved into the ZOOM_BOX view, dropping boxes mostly outside it."""
    zx1, zy1, zx2, zy2 = ZOOM_BOX
    zw, zh = zx2 - zx1, zy2 - zy1
    out = []
    for r in rows:
        c = r.split()[0]
        x1, y1, x2, y2 = xyxy(r)
        cx1, cy1, cx2, cy2 = max(x1, zx1), max(y1, zy1), min(x2, zx2), min(y2, zy2)
        if cx2 <= cx1 or cy2 <= cy1 or (cx2 - cx1) * (cy2 - cy1) < 0.6 * (x2 - x1) * (y2 - y1):
            continue
        out.append(f"{c} {((cx1 + cx2) / 2 - zx1) / zw:.6f} {((cy1 + cy2) / 2 - zy1) / zh:.6f} "
                   f"{(cx2 - cx1) / zw:.6f} {(cy2 - cy1) / zh:.6f}")
    return out


def split():
    """v2's frames plus v3's, hard-linked into images/{train,val} and labels/{train,val}, plus
    each training frame's middle as the app's zoom pass sees it."""
    import cv2

    for d in ("images", "labels"):
        shutil.rmtree(V3 / d, ignore_errors=True)
    shutil.rmtree(ZOOM, ignore_errors=True)
    ZOOM.mkdir(parents=True)
    where, pos, mined_neg, neg, val = frame_sets()
    train = pos + neg[: neg_count(pos)]
    for part, stems in (("train", train), ("val", val)):
        (V3 / "images" / part).mkdir(parents=True)
        (V3 / "labels" / part).mkdir(parents=True)
        for s in stems:
            (V3 / "images" / part / f"{s}.jpg").hardlink_to(where[s][0] / f"{s}.jpg")
            rows = merged(s, where)
            (V3 / "labels" / part / f"{s}.txt").write_text("".join(r + "\n" for r in rows))

    zx1, zy1, zx2, zy2 = ZOOM_BOX
    zoomed = zoomed_neg = 0
    rng = random.Random(1)
    for s in train:
        rows = zoom_rows(merged(s, where))
        if not rows:
            if rng.random() > ZOOM_NEG_SHARE * len(pos) / max(len(train) - len(pos), 1):
                continue
            zoomed_neg += 1
        img = cv2.imread(str(where[s][0] / f"{s}.jpg"))
        H, W = img.shape[:2]
        crop = img[int(zy1 * H):int(zy2 * H), int(zx1 * W):int(zx2 * W)]
        cv2.imwrite(str(V3 / "images" / "train" / f"{s}_zoom.jpg"), crop, [cv2.IMWRITE_JPEG_QUALITY, 92])
        (V3 / "labels" / "train" / f"{s}_zoom.txt").write_text("".join(r + "\n" for r in rows))
        zoomed += 1

    yaml = HERE / "data_v3.yaml"
    yaml.write_text(f"path: {V3}\ntrain: images/train\nval: images/val\n"
                    "names: {0: enemy_body, 1: enemy_head}\n")
    count = lambda part, c: sum(l.startswith(f"{c} ") for p in (V3 / "labels" / part).glob("*.txt")
                                for l in p.read_text().splitlines())
    small = lambda part: sum(l.startswith("0 ") and float(l.split()[4]) < 0.1
                             for p in (V3 / "labels" / part).glob("*.txt") if "_zoom" not in p.stem
                             for l in p.read_text().splitlines())
    print(f"train: {len(train)} frames ({len(pos)} with enemies; {len(mined_neg)} mined frames "
          f"with no teacher boxes left out) "
          f"+ {zoomed} zoomed views ({zoomed_neg} without enemies), "
          f"{count('train', 0)} bodies ({small('train')} far away), {count('train', 1)} heads")
    print(f"val:   {len(val)} frames, {count('val', 0)} bodies ({small('val')} far away), "
          f"{count('val', 1)} heads -> {yaml}")


def sheet(n, out, prefix=""):
    from PIL import Image, ImageDraw

    labs = [p for p in sorted(LABELS.glob(f"{prefix}*.txt")) if confident(p)]
    random.Random(1).shuffle(labs)
    W, H = 480, 270
    img = Image.new("RGB", (W * 4, H * ((n + 3) // 4)))
    for k, lab in enumerate(labs[:n]):
        im = Image.open(FRAMES / f"{lab.stem}.jpg").convert("RGB").resize((W, H))
        d = ImageDraw.Draw(im)
        for row in confident(lab):
            c, x, y, w, h = row.split()
            x, y, w, h = (float(v) for v in (x, y, w, h))
            d.rectangle([(x - w / 2) * W, (y - h / 2) * H, (x + w / 2) * W, (y + h / 2) * H],
                        outline=(255, 0, 0) if c == "1" else (0, 255, 0), width=2)
        d.text((4, 4), lab.stem, fill=(255, 255, 0))
        img.paste(im, ((k % 4) * W, (k // 4) * H))
    img.save(out, quality=85)
    print(f"sheet -> {out}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sheet", type=int, default=0, help="draw this many labeled v3 frames")
    ap.add_argument("--sheet-prefix", default="", help="only frames whose name starts with this")
    ap.add_argument("--sheet-out", default=str(HERE / "runs" / "autolabel_v3_sheet.jpg"))
    ap.add_argument("--skip-label", action="store_true", help="only split what's labeled")
    ap.add_argument("--skip-tiles", action="store_true", help="no zoomed pass for far-away players")
    args = ap.parse_args()

    if not args.skip_label:
        kaggle_images()
        kaggle_videos()
        own_videos()
        mine_half_steps()
        label_frames(FRAMES, LABELS)
        if not args.skip_tiles:
            tile_pass()
    split()
    if args.sheet:
        Path(args.sheet_out).parent.mkdir(parents=True, exist_ok=True)
        sheet(args.sheet, args.sheet_out, args.sheet_prefix)


if __name__ == "__main__":
    main()
