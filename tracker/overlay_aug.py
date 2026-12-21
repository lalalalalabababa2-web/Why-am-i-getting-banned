"""Training-time augmentation: draw the app's own boxes onto training pictures.

The phone's screen capture includes the app's overlay, so the model sees its own boxes: on the
enemy, lagging behind a fast swipe, or left on a wall where an enemy just was. Pictures without
them teach it nothing about those. This draws them the way the app does (BoxPainter.kt): red
head boxes with a dot, green body boxes, dashed red head-guess circles, colored "#123" chips and
the yellow status line, around real enemies (shifted, as when they lag) and on empty spots.
Labels are not changed: a drawn box is never an enemy by itself.

It also pastes the game's run and crouch buttons (button_shapes.png, averaged from training
matches), at any place, size, color and strength. They are drawn as little people and were the
Fast model's most common mistake.

    import overlay_aug; overlay_aug.install(p=0.5)   # before model.train()
"""

import random
from pathlib import Path

import cv2
import numpy as np
from ultralytics.data import augment
from ultralytics.utils.ops import xywh2xyxy

_shapes = cv2.imread(str(Path(__file__).with_name("button_shapes.png")), 0)
BUTTONS = [m.astype(np.float32) / 255 for m in np.hsplit(_shapes, 2)]
RED = (40, 40, 255)  # BGR, as the training pipeline uses
GREEN = (60, 220, 60)
CHIPS = [(53, 57, 229), (229, 136, 30), (71, 160, 67), (0, 124, 245), (170, 36, 142),
         (167, 151, 0), (96, 27, 216), (55, 64, 93)]
STATUS = ["Bot Train  screen {} fps  AI {}/s (Fast, GPU)  prep {} ms  model {} ms  post 1 ms  "
          "cam 0 ms  follow {}.{} ms  enemies {}"]


def _boxes(labels):
    """Labeled boxes as (cls, x1, y1, x2, y2) in pixels, whatever format the pipeline holds."""
    inst = labels["instances"]
    img = labels["img"]
    h, w = img.shape[:2]
    b = np.array(inst.bboxes, dtype=np.float32).copy()
    if not len(b):
        return []
    fmt = inst._bboxes.format
    if fmt == "xywh":
        b = xywh2xyxy(b)
    elif fmt == "ltwh":
        b[:, 2:] += b[:, :2]
    if inst.normalized:
        b[:, [0, 2]] *= w
        b[:, [1, 3]] *= h
    return [(int(c), *bb) for c, bb in zip(np.array(labels["cls"]).reshape(-1), b)]


def _dashed_circle(img, cx, cy, r, color, t):
    for a in range(0, 360, 40):
        cv2.ellipse(img, (int(cx), int(cy)), (int(r), int(r)), 0, a, a + 24, color, t, cv2.LINE_AA)


def _chip(img, x, y, t):
    text = f"#{random.randint(1, 600)}"
    fs = random.uniform(0.25, 0.4)
    (tw, th), _ = cv2.getTextSize(text, cv2.FONT_HERSHEY_SIMPLEX, fs, 1)
    x, y = int(x), int(y)
    x2, y1 = x + tw + 4, y - th - 4
    if y1 < 0 or x2 >= img.shape[1] or x < 0:
        return
    roi = img[y1:y, x:x2]
    chip = np.empty_like(roi)
    chip[:] = random.choice(CHIPS)
    img[y1:y, x:x2] = cv2.addWeighted(roi, 0.18, chip, 0.82, 0)
    cv2.putText(img, text, (x + 2, y - 2), cv2.FONT_HERSHEY_SIMPLEX, fs, (255, 255, 255), 1, cv2.LINE_AA)


def _body(img, x1, y1, x2, y2, t):
    cv2.rectangle(img, (int(x1), int(y1)), (int(x2), int(y2)), GREEN, max(1, t - 1), cv2.LINE_AA)
    if random.random() < 0.5:  # no head found: the head-guess circle and the chip
        r = max(2 * t, 0.22 * (x2 - x1))
        _dashed_circle(img, (x1 + x2) / 2, y1 + r * 1.1, r, RED, t)
        _chip(img, (x1 + x2) / 2 - r, y1, t)


def _head(img, x1, y1, x2, y2, t):
    cv2.rectangle(img, (int(x1), int(y1)), (int(x2), int(y2)), RED, t, cv2.LINE_AA)
    cv2.circle(img, (int((x1 + x2) / 2), int((y1 + y2) / 2)), max(1, int(1.2 * t)), RED, -1, cv2.LINE_AA)
    _chip(img, x1, y1, t)


def buttons(labels):
    """One to three run/crouch buttons, never over most of a player."""
    img = labels["img"]
    h, w = img.shape[:2]
    boxes = _boxes(labels)
    for _ in range(random.choice((1, 1, 2, 3))):
        s = int(random.uniform(0.05, 0.24) * h)  # the whole button; the figure is 2/3 of it
        x, y = random.randint(0, w - s - 1), random.randint(0, h - s - 1)
        if any(min(x + s, x2) - max(x, x1) > 0.5 * (x2 - x1) and min(y + s, y2) - max(y, y1) > 0.3 * (y2 - y1)
               for _, x1, y1, x2, y2 in boxes):
            continue
        shape = random.choice(BUTTONS)
        if random.random() < 0.2:
            shape = shape[:, ::-1]
        fig = cv2.resize(shape, (s, s), interpolation=cv2.INTER_AREA)[..., None] * random.uniform(0.3, 1)
        disc = np.zeros((s, s), np.float32)
        cv2.circle(disc, (s // 2, s // 2), max(1, s // 2 - 1), 1.0, -1, cv2.LINE_AA)
        disc = disc[..., None] * random.choice((0, random.uniform(0.1, 0.6)))
        g = random.randint(170, 255)
        color = random.choice(((g, g, g), (g, g, g), (int(g * 0.5), int(g * 0.88), g)))  # white or yellow
        roi = img[y:y + s, x:x + s].astype(np.float32)
        roi = roi * (1 - disc) + random.randint(10, 70) * disc
        img[y:y + s, x:x + s] = (roi * (1 - fig) + np.array(color, np.float32) * fig).astype(np.uint8)
    return labels


def draw(labels):
    img = labels["img"]
    h, w = img.shape[:2]
    t = random.choice((1, 2, 2, 3))
    for c, x1, y1, x2, y2 in _boxes(labels):
        if random.random() > 0.6:
            continue
        bw, bh = x2 - x1, y2 - y1
        dx, dy = random.gauss(0, 0.15 * bw), random.gauss(0, 0.08 * bh)
        if random.random() < 0.35:  # lagging behind a fast move or swipe
            dx += random.choice((-1, 1)) * random.uniform(0.6, 2.5) * max(bw, 8)
            dy += random.gauss(0, 0.3 * bh)
        s = random.uniform(0.9, 1.15)
        cx, cy = (x1 + x2) / 2 + dx, (y1 + y2) / 2 + dy
        box = (cx - bw * s / 2, cy - bh * s / 2, cx + bw * s / 2, cy + bh * s / 2)
        (_head if c == 1 else _body)(img, *box, t)
    for _ in range(random.choice((0, 0, 1, 1, 2, 3))):  # left behind on a wall or the floor
        bh = random.uniform(0.04, 0.35) * h
        bw = bh / random.uniform(1.5, 3.5)
        x1, y1 = random.uniform(0, w - bw), random.uniform(0, h - bh)
        if random.random() < 0.7:
            _body(img, x1, y1, x1 + bw, y1 + bh, t)
        else:
            s = bw * random.uniform(0.25, 0.5)
            _head(img, x1, y1, x1 + s, y1 + s * 1.2, t)
    if random.random() < 0.3:
        text = STATUS[0].format(random.randint(60, 125), random.randint(5, 25), random.randint(8, 30),
                                random.randint(30, 60), random.randint(0, 4), random.randint(0, 9),
                                random.randint(0, 4))
        cv2.putText(img, text, (random.randint(0, w // 4), random.randint(8, h // 3)),
                    cv2.FONT_HERSHEY_SIMPLEX, random.uniform(0.25, 0.4), (0, 255, 255), 1, cv2.LINE_AA)
    return labels


def install(p=0.5):
    """Runs after mosaic, affine and mix-up, before the color jitter, in every data worker."""
    original = augment.Albumentations.__call__

    def call(self, labels):
        labels = original(self, labels)
        if p > 0 and random.random() < p:
            labels = draw(labels)
        if p > 0 and random.random() < 0.5:
            labels = buttons(labels)
        return labels

    augment.Albumentations.__call__ = call
