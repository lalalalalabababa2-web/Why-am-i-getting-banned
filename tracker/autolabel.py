"""Build the v2 dataset: frames from all 17 match videos, labeled by a large pose model.

    python autolabel.py                 # everything; safe to stop and run again, it resumes
    python autolabel.py --sheet 24      # also draw 24 random labeled frames to check by eye

1. Downloads the 17 source videos (3.6 GB, 259 minutes) from the same Hugging Face dataset.
2. Extracts one frame every 1.5 s at 960 px wide (about 10,000 frames).
3. Labels each frame with YOLO11x-pose (the "teacher"). Every person it finds becomes an
   enemy_body box. The enemy_head box is built from the face keypoints (nose, eyes, ears), so it
   hugs the head instead of covering head and shoulders like the original labels. The teacher
   finds players that are half hidden behind cars, trees and walls, far away, crouching, and
   knocked down crawling, which the original labels mostly skipped.
4. Drops the player's own character (a screen-position rule like get_data.py's) and junk.
5. Most frames show no enemy, so for every training frame that has one it also takes the
   frames half a second before and after, and labels those: about three times the enemy
   pictures, mid-move, ducking behind cover, going down.
6. Splits by video, so validation frames come from matches the model never trained on, and
   writes data_v2.yaml.

Teammates look like any other player, so the teacher boxes them too.
"""

import argparse
import json
import random
import re
import subprocess
import urllib.request
from pathlib import Path

import numpy as np


HERE = Path(__file__).resolve().parent
DATA = HERE / "datasets"
VIDEOS = DATA / "videos"
V2 = DATA / "bot_v2"
FRAMES = V2 / "frames"
LABELS = V2 / "labels_all"
REPO = "amer224/freefire-realgame-ds"

# Four whole matches (about 8% of the footage) kept out of training for an honest score.
VAL_VIDEOS = {"Hg6eET9LIMs", "O5fHr3-GhP0", "P_itov3W6l4", "lFSXC7mvC5A"}

TEACHER = "yolo11x-pose.pt"
TEACHER_IMGSZ = 960
PERSON_CONF = 0.30
FACE_KP_CONF = 0.35
LABEL_CONF = 0.45  # boxes the teacher is less sure of are mostly HUD icons, effects or the player
NEG_PER_POS = 0.5  # enemy-free frames kept for training, per frame with enemies
DENSE_OFFSETS = {"m": -0.5, "p": 0.5}  # seconds around each training frame with enemies
STEP = 1.5  # seconds between first-pass frames (fps=2/3)


def video_of(stem):
    """'F9d35_J7I3I_00580' and 'F9d35_J7I3I_00580_p' -> 'F9d35_J7I3I'."""
    return re.sub(r"_\d{5}(_[a-z])?$", "", stem)


def download_videos():
    VIDEOS.mkdir(parents=True, exist_ok=True)
    api = f"https://huggingface.co/api/datasets/{REPO}/tree/main/videos"
    names = [f["path"].split("/")[-1] for f in json.load(urllib.request.urlopen(api))]
    for name in names:
        dst = VIDEOS / name
        if dst.exists():
            continue
        print(f"downloading {name}")
        tmp = dst.with_suffix(".part")
        urllib.request.urlretrieve(f"https://huggingface.co/datasets/{REPO}/resolve/main/videos/{name}", tmp)
        tmp.rename(dst)


def extract_frames():
    FRAMES.mkdir(parents=True, exist_ok=True)
    for video in sorted(VIDEOS.glob("*.mp4")):
        done = FRAMES / f".{video.stem}.done"
        if done.exists():
            continue
        print(f"extracting {video.name}")
        subprocess.run(["ffmpeg", "-loglevel", "error", "-nostdin", "-y", "-i", str(video),
                        "-vf", "fps=2/3,scale=960:-2", "-q:v", "3",
                        str(FRAMES / f"{video.stem}_%05d.jpg")], check=True)
        done.touch()


def is_own_character(cx, cy, w, h):
    """The player's own character, in normalized box coordinates.

    A little wider than get_data.py's rule (x 0.38-0.48, y 0.54-0.78): the teacher's boxes
    include the gun, and a crouching player sits lower and further left.
    """
    return 0.35 <= cx <= 0.50 and 0.52 <= cy <= 0.80 and h >= 0.22


def densify():
    """Frames 0.5 s before and after each first-pass training frame that has an enemy."""
    added = 0
    for lab in sorted(LABELS.glob("*_?????.txt")):  # first-pass frames only
        video = video_of(lab.stem)
        if video in VAL_VIDEOS or not lab.read_text().strip():
            continue
        # ffmpeg's fps filter numbers from 1 and takes frame k from the middle of its 1.5 s slot.
        t = (int(lab.stem[-5:]) - 0.5) * STEP
        for tag, off in DENSE_OFFSETS.items():
            out = FRAMES / f"{lab.stem}_{tag}.jpg"
            if out.exists() or t + off < 0:
                continue
            subprocess.run(["ffmpeg", "-loglevel", "error", "-nostdin", "-y", "-ss", f"{t + off:.3f}",
                            "-i", str(VIDEOS / f"{video}.mp4"), "-frames:v", "1",
                            "-vf", "scale=960:-2", "-q:v", "3", str(out)], check=False)
            added += out.exists()
    print(f"densify: {added} new frames around enemies")


def head_box(kp, body):
    """Head box (x1, y1, x2, y2) from the face keypoints, or None if the face isn't found.

    kp: 17x3 COCO keypoints in pixels; 0-4 are nose, eyes and ears.
    """
    face = kp[:5][kp[:5, 2] > FACE_KP_CONF]
    if len(face) < 2:
        return None
    bx1, by1, bx2, by2 = body
    cx, cy = face[:, 0].mean(), face[:, 1].mean()
    spread = max(np.ptp(face[:, 0]), np.ptp(face[:, 1]))
    # min(w, h) is the body's thickness, which also works for players lying down.
    s = max(spread * 1.3, 0.3 * min(bx2 - bx1, by2 - by1))
    # Eyes sit a bit below the middle of the head, so the box reaches further up than down.
    x1, y1, x2, y2 = cx - 0.6 * s, cy - 0.75 * s, cx + 0.6 * s, cy + 0.55 * s
    return max(x1, bx1), max(y1, by1), min(x2, bx2), min(y2, by2)


def label_frames(frames=FRAMES, labels=LABELS):
    from ultralytics import YOLO

    labels.mkdir(parents=True, exist_ok=True)
    todo = [f for f in sorted(frames.glob("*.jpg")) if not (labels / (f.stem + ".txt")).exists()]
    print(f"labeling {len(todo)} frames ({len(list(labels.glob('*.txt')))} already done)")
    if not todo:
        return
    teacher = YOLO(TEACHER)
    for i, frame in enumerate(todo, 1):
        r = teacher.predict(str(frame), imgsz=TEACHER_IMGSZ, conf=PERSON_CONF, classes=[0],
                            device="cpu", verbose=False)[0]
        H, W = r.orig_shape
        rows = []
        if r.boxes is not None and len(r.boxes):
            boxes = r.boxes.xyxy.cpu().numpy()
            confs = r.boxes.conf.cpu().numpy()
            kps = r.keypoints.data.cpu().numpy()
            for body, conf, kp in zip(boxes, confs, kps):
                x1, y1, x2, y2 = body
                w, h = (x2 - x1) / W, (y2 - y1) / H
                cx, cy = (x1 + x2) / 2 / W, (y1 + y2) / 2 / H
                if is_own_character(cx, cy, w, h):
                    continue
                if (h > 0.6 or w > 0.4) and conf < 0.6:  # clouds, parachutes, gloo walls
                    continue
                rows.append(f"0 {cx:.6f} {cy:.6f} {w:.6f} {h:.6f} {conf:.3f}")
                hb = head_box(kp, body)
                if hb:
                    hx1, hy1, hx2, hy2 = hb
                    rows.append(f"1 {(hx1 + hx2) / 2 / W:.6f} {(hy1 + hy2) / 2 / H:.6f} "
                                f"{(hx2 - hx1) / W:.6f} {(hy2 - hy1) / H:.6f} {conf:.3f}")
        # The teacher's confidence is kept as a 6th column for the sheet; split() strips it.
        (labels / (frame.stem + ".txt")).write_text("".join(r + "\n" for r in rows))
        if i % 100 == 0 or i == len(todo):
            print(f"labeled {i}/{len(todo)}", flush=True)


def is_own_closeup(cx, cy, w, h):
    """The player's own character in any pose, and junk the teacher boxes in the same spot.

    - Close camera (aiming, Clash Squad rooms, the round and BOOYAH screens): over 42% of the
      frame tall and left of center, where a real enemy that close almost never is.
    - The same zone as the app's SelfFilter: standing, aiming, parachuting or knocked down at the
      third-person camera's spot. A check of 20 random boxes there found about 17 that were the
      player, a shop menu or an end screen, so the few real enemies lost are worth it.
    """
    closeup = h >= 0.42 and cx < 0.45
    standing = 0.34 <= cx <= 0.54 and 0.45 <= cy <= 0.88 and h >= 0.25
    low = 0.30 <= cx <= 0.58 and 0.60 <= cy <= 0.92 and h >= 0.12 and w >= 0.12  # crouched, prone
    return closeup or standing or low


def confident(lab):
    """A frame's label rows the teacher was at least LABEL_CONF sure of, without the player's
    close-up character. Each head row follows its body row, so a dropped body drops its head."""
    keep, drop_head = [], False
    for r in (l.split() for l in lab.read_text().splitlines() if l.strip()):
        cls, (x, y, w, h), conf = r[0], map(float, r[1:5]), float(r[5])
        if cls == "1":
            if not drop_head and conf >= LABEL_CONF:
                keep.append(" ".join(r[:5]))
            continue
        drop_head = conf < LABEL_CONF or is_own_closeup(x, y, w, h)
        if not drop_head:
            keep.append(" ".join(r[:5]))
    return keep


def split():
    """Hard-link frames and labels into images/{train,val} and labels/{train,val}."""
    import shutil

    for d in ("images", "labels"):
        shutil.rmtree(V2 / d, ignore_errors=True)
    pos, neg, val = [], [], []
    for lab in sorted(LABELS.glob("*.txt")):
        video = video_of(lab.stem)
        has = bool(confident(lab))
        (val if video in VAL_VIDEOS else pos if has else neg).append(lab.stem)
    random.Random(0).shuffle(neg)
    train = pos + neg[: int(len(pos) * NEG_PER_POS)]
    for part, stems in (("train", train), ("val", val)):
        (V2 / "images" / part).mkdir(parents=True)
        (V2 / "labels" / part).mkdir(parents=True)
        for s in stems:
            (V2 / "images" / part / f"{s}.jpg").hardlink_to(FRAMES / f"{s}.jpg")
            rows = confident(LABELS / f"{s}.txt")
            (V2 / "labels" / part / f"{s}.txt").write_text("".join(r + "\n" for r in rows))

    yaml = HERE / "data_v2.yaml"
    yaml.write_text(f"path: {V2}\ntrain: images/train\nval: images/val\n"
                    "names: {0: enemy_body, 1: enemy_head}\n")
    count = lambda part, c: sum(l.startswith(f"{c} ") for p in (V2 / "labels" / part).glob("*.txt")
                                for l in p.read_text().splitlines())
    print(f"train: {len(train)} frames ({len(pos)} with enemies), "
          f"{count('train', 0)} bodies, {count('train', 1)} heads")
    print(f"val:   {len(val)} frames from {len(VAL_VIDEOS)} held-out matches, "
          f"{count('val', 0)} bodies, {count('val', 1)} heads -> {yaml}")


def sheet(n, out):
    from PIL import Image, ImageDraw

    labs = [p for p in sorted(LABELS.glob("*.txt")) if confident(p)]
    random.Random(1).shuffle(labs)
    W, H = 480, 270
    img = Image.new("RGB", (W * 4, H * ((n + 3) // 4)))
    for k, lab in enumerate(labs[:n]):
        im = Image.open(FRAMES / f"{lab.stem}.jpg").convert("RGB").resize((W, H))
        d = ImageDraw.Draw(im)
        for line in lab.read_text().splitlines():
            c, x, y, w, h, conf = line.split()
            if float(conf) < LABEL_CONF:
                continue
            x, y, w, h = (float(v) for v in (x, y, w, h))
            d.rectangle([(x - w / 2) * W, (y - h / 2) * H, (x + w / 2) * W, (y + h / 2) * H],
                        outline=(255, 0, 0) if c == "1" else (0, 255, 0), width=2)
            if c == "0":
                d.text(((x - w / 2) * W + 2, (y - h / 2) * H + 1), conf, fill=(255, 255, 0))
        img.paste(im, ((k % 4) * W, (k // 4) * H))
    img.save(out, quality=85)
    print(f"sheet -> {out}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sheet", type=int, default=0, help="draw this many labeled frames")
    ap.add_argument("--sheet-out", default=str(HERE / "runs" / "autolabel_sheet.jpg"))
    ap.add_argument("--skip-label", action="store_true", help="only split what's labeled")
    args = ap.parse_args()

    download_videos()
    extract_frames()
    if not args.skip_label:
        label_frames()
        densify()
        label_frames()
    split()
    if args.sheet:
        Path(args.sheet_out).parent.mkdir(parents=True, exist_ok=True)
        sheet(args.sheet, args.sheet_out)


if __name__ == "__main__":
    main()
