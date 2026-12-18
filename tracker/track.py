"""Track Free Fire enemies' heads in a recording, a screenshot, or a live part of the screen.

    python track.py --source clip.mp4 --save tracked.mp4
    python track.py --source screen --region 0,40,1280,720
    python track.py --source shot.jpg

Each enemy keeps a numbered ID across frames (ByteTrack). Heads are red, bodies
green (--bodies to show them). Press q in the window to quit.
"""

import argparse
import time
from pathlib import Path

import cv2
import numpy as np
import torch
from ultralytics import YOLO

HERE = Path(__file__).resolve().parent
BODY, HEAD = 0, 1
RED, GREEN, WHITE = (40, 40, 255), (60, 220, 60), (255, 255, 255)


def pick_device():
    if torch.cuda.is_available():
        return "0"
    if torch.backends.mps.is_available():
        return "mps"
    return "cpu"


def screen_frames(region):
    import mss  # pip install mss; macOS needs Screen Recording permission for the terminal

    with mss.mss() as sct:
        if region:
            x, y, w, h = region
            mon = {"left": x, "top": y, "width": w, "height": h}
        else:
            mon = sct.monitors[1]
        while True:
            shot = np.asarray(sct.grab(mon))           # BGRA
            yield np.ascontiguousarray(shot[:, :, :3])  # BGR


def video_frames(cap):
    while True:
        ok, frame = cap.read()
        if not ok:
            return
        yield frame


def draw(frame, result, show_bodies):
    boxes = result.boxes
    if boxes is None or len(boxes) == 0:
        return 0
    xyxy = boxes.xyxy.cpu().numpy().astype(int)
    cls = boxes.cls.cpu().numpy().astype(int)
    conf = boxes.conf.cpu().numpy()
    ids = boxes.id.cpu().numpy().astype(int) if boxes.id is not None else [None] * len(cls)
    heads = 0
    # Line width and text scale follow frame size so labels stay readable on 4K captures.
    lw = max(2, frame.shape[1] // 640)
    fs = 0.45 * lw
    for (x1, y1, x2, y2), c, p, tid in zip(xyxy, cls, conf, ids):
        if c == BODY and not show_bodies:
            continue
        color = RED if c == HEAD else GREEN
        cv2.rectangle(frame, (x1, y1), (x2, y2), color, lw)
        if c == HEAD:
            heads += 1
            cv2.circle(frame, ((x1 + x2) // 2, (y1 + y2) // 2), lw + 1, color, -1)
        label = f"{'head' if c == HEAD else 'body'}{'' if tid is None else f' #{tid}'} {p:.2f}"
        (tw, th), _ = cv2.getTextSize(label, cv2.FONT_HERSHEY_SIMPLEX, fs, 1)
        cv2.rectangle(frame, (x1, y1 - th - 6), (x1 + tw + 4, y1), color, -1)
        cv2.putText(frame, label, (x1 + 2, y1 - 4), cv2.FONT_HERSHEY_SIMPLEX, fs, WHITE, 1,
                    cv2.LINE_AA)
    return heads


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", required=True, help="video, image, or 'screen'")
    ap.add_argument("--weights", default=str(HERE / "weights" / "ff_head.pt"))
    ap.add_argument("--region", help="screen region x,y,w,h (default: whole main display)")
    ap.add_argument("--imgsz", type=int, default=416)
    ap.add_argument("--conf", type=float, default=0.35)
    ap.add_argument("--bodies", action="store_true", help="also draw body boxes")
    ap.add_argument("--save", help="write the annotated video or image here")
    ap.add_argument("--no-show", action="store_true", help="no preview window")
    ap.add_argument("--device", default=None)
    args = ap.parse_args()

    model = YOLO(args.weights)
    device = args.device or pick_device()
    infer = dict(imgsz=args.imgsz, conf=args.conf, device=device, verbose=False)

    src = args.source
    if src != "screen" and Path(src).suffix.lower() in {".jpg", ".jpeg", ".png", ".webp", ".bmp"}:
        frame = cv2.imread(src)
        if frame is None:
            raise SystemExit(f"can't read {src}")
        n = draw(frame, model.predict(frame, **infer)[0], args.bodies)
        out = args.save or str(Path(src).with_name(Path(src).stem + "_tracked.jpg"))
        cv2.imwrite(out, frame)
        print(f"{n} head(s) -> {out}")
        if not args.no_show:
            cv2.imshow("ff tracker", frame)
            cv2.waitKey(0)
        return

    writer, fps_in = None, 30.0
    if src == "screen":
        region = tuple(int(v) for v in args.region.split(",")) if args.region else None
        frames = screen_frames(region)
    else:
        cap = cv2.VideoCapture(src)
        if not cap.isOpened():
            raise SystemExit(f"can't open {src}")
        fps_in = cap.get(cv2.CAP_PROP_FPS) or 30.0
        frames = video_frames(cap)

    t_prev, fps = time.perf_counter(), 0.0
    for frame in frames:
        result = model.track(frame, persist=True, tracker="bytetrack.yaml", **infer)[0]
        n = draw(frame, result, args.bodies)

        now = time.perf_counter()
        fps = 0.9 * fps + 0.1 / max(now - t_prev, 1e-6)
        t_prev = now
        cv2.putText(frame, f"{fps:4.1f} fps  heads: {n}", (10, 28), cv2.FONT_HERSHEY_SIMPLEX,
                    0.8, (0, 255, 255), 2, cv2.LINE_AA)

        if args.save:
            if writer is None:
                h, w = frame.shape[:2]
                writer = cv2.VideoWriter(args.save, cv2.VideoWriter_fourcc(*"mp4v"), fps_in, (w, h))
            writer.write(frame)
        if not args.no_show:
            cv2.imshow("ff tracker", frame)
            if cv2.waitKey(1) & 0xFF == ord("q"):
                break

    if writer:
        writer.release()
        print(f"saved {args.save}")
    cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
