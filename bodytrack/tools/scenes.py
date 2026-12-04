"""Renders the test scenes for the simulations: MJPEG video + exact ground truth.

usage: python3 tools/scenes.py OUT_DIR [scene ...]   (default: all scenes)

Every person is a cut-out of the demo person (tools/assets: mask from
MediaPipe's segmentation, keypoints from the heavy model), placed with its own
size, lean, mirror, shirt colour and brightness, walking back and forth on its
own path. Ground truth per frame and person: the 17 COCO keypoints in frame
pixels, whether each one can be seen (on the person's own pixels, not behind
someone or something, inside the frame), and the person's height.

Scenes (1280x720, 30 fps, 6 s):
  few        5 people, two pairs crossing in front of each other
  crowd100   120 people in rows, front rows walking through each other
  blocking   30 people behind a passing bus, pillars and a barrier
  sun        30 people facing into a low sun: glare, rays, flare, washout
  half       8 people cut by the frame: waist-up, heads cut, half out at the sides
  everything 100 people with blocking, sun and cut-off bodies together
  fast       6 people sprinting (up to ~5 body heights/s, ~8 m/s) and jumping,
             with the motion blur of a 1/60 s exposure
  dark       12 people in a dim room as a phone sees it: about a fifth of
             the light, shadows crushed, sensor noise, 8-bit
  darkcrowd  40 people in rows, as dark as `dark`
"""
import json
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

HERE = Path(__file__).resolve().parent
W, H, FPS, SECONDS = 1280, 720, 30, 6
COCO_FROM_BP = [0, 2, 5, 7, 8, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28]
FLIP = [0, 2, 1, 4, 3, 6, 5, 8, 7, 10, 9, 12, 11, 14, 13, 16, 15]

photo = np.array(Image.open(HERE.parent / 'web/public/demo-body.webp').convert('RGB'))
mask = np.array(Image.open(HERE / 'assets/demo-mask.png').convert('L')).astype(np.float32) / 255
landmarks = np.array(json.load(open(HERE / 'assets/demo-landmarks.json')))
ys, xs = np.where(mask > 0.5)
X0, X1, Y0, Y1 = xs.min() - 6, xs.max() + 6, ys.min() - 6, ys.max() + 6
TILE = photo[Y0:Y1, X0:X1]
TILE_MASK = mask[Y0:Y1, X0:X1]
TILE_KP = np.stack([landmarks[COCO_FROM_BP, 0] * photo.shape[1] - X0, landmarks[COCO_FROM_BP, 1] * photo.shape[0] - Y0], 1)
TH, TW = TILE.shape[:2]
BODY_TOP = TILE_KP[:, 1].min() - 0.07 * TH  # crown, above the eyes
BODY_H = TH - BODY_TOP  # crown to soles, in tile pixels


def hue_rotate(rgb, degrees):
    hsv = np.array(Image.fromarray(rgb).convert('HSV'))
    hsv[..., 0] = (hsv[..., 0].astype(int) + int(degrees / 360 * 255)) % 256
    return np.array(Image.fromarray(hsv, 'HSV').convert('RGB'))


class Person:
    """One cut-out, prepared once at its size; moves along a path."""

    def __init__(self, rng, pid, height, foot, x0, amplitude, period, phase):
        self.id = pid
        s = height / BODY_H
        w, h = max(8, int(TW * s)), max(8, int(TH * s))
        tile = np.array(Image.fromarray(TILE).resize((w, h), Image.BILINEAR))
        m = np.array(Image.fromarray((TILE_MASK * 255).astype(np.uint8)).resize((w, h), Image.BILINEAR)).astype(np.float32) / 255
        kp = TILE_KP * [w / TW, h / TH]
        if rng.random() < 0.75:  # shirt colour: the torso quad only, skin stays
            poly = Image.new('L', (w, h), 0)
            q = kp[[5, 6, 12, 11]].copy()
            q[:2] += (q[3::-1][:2] - q[:2]) * 0.18  # top edge below the neckline
            c = q.mean(0)
            ImageDraw.Draw(poly).polygon([tuple(v) for v in c + (q - c) * [1.12, 1.04]], fill=255)
            tile = np.where(np.array(poly)[..., None] > 0, hue_rotate(tile, rng.uniform(25, 335)), tile)
        tile = np.clip(tile.astype(np.float32) * rng.uniform(0.7, 1.2), 0, 255)
        if rng.random() < 0.5:
            tile, m = tile[:, ::-1], m[:, ::-1]
            kp = np.stack([w - kp[:, 0], kp[:, 1]], 1)[FLIP]
        lean = rng.uniform(-7, 7)
        if abs(lean) > 0.5:
            # Pad, then lean the body about the middle of its feet; the
            # keypoints get the same rotation (PIL: counter-clockwise, y down).
            pad = int(0.14 * h)
            rgba = np.zeros((h + pad, w + 2 * pad, 4), np.float32)
            rgba[pad:, pad:pad + w, :3] = tile
            rgba[pad:, pad:pad + w, 3] = m * 255
            cx, cy = pad + w / 2, pad + h
            turned = np.array(Image.fromarray(rgba.astype(np.uint8), 'RGBA').rotate(lean, Image.BILINEAR, center=(cx, cy))).astype(np.float32)
            a = np.radians(lean)
            dx, dy = kp[:, 0] + pad - cx, kp[:, 1] + pad - cy
            kp = np.stack([cx + dx * np.cos(a) + dy * np.sin(a), cy - dx * np.sin(a) + dy * np.cos(a)], 1)
            tile, m = turned[..., :3], turned[..., 3] / 255
        self.tile, self.mask, self.kp = tile, m, kp
        self.h, self.w = m.shape
        self.height = height
        self.foot, self.x0, self.amplitude, self.period, self.phase = foot, x0, amplitude, period, phase
        self.bob = rng.uniform(0.006, 0.014) * height

    shuffle = (0, 1, 0)  # extra sway: amplitude, period, phase
    jump = (0, 1, 0)  # hops: height, period, phase

    def place(self, t):
        x = self.x0 + self.amplitude * np.sin(2 * np.pi * t / self.period + self.phase)
        a, period, phase = self.shuffle
        x += a * np.sin(2 * np.pi * t / period + phase)
        y = self.foot + self.bob * np.sin(4 * np.pi * t / self.period + self.phase)
        height, period, phase = self.jump
        y -= height * abs(np.sin(np.pi * t / period + phase))
        return int(round(x - self.w / 2)), int(round(y - self.h))


def background(rng):
    top, bottom = rng.uniform(70, 150, 3), rng.uniform(40, 110, 3)
    bg = top[None, None] + (bottom - top)[None, None] * np.linspace(0, 1, H)[:, None, None]
    bg = np.broadcast_to(bg, (H, W, 3)).copy()
    # ground plane and a few blurry shapes so it isn't flat
    bg[int(H * 0.55):] *= 0.85
    for _ in range(8):
        x, y, r = rng.uniform(0, W), rng.uniform(0, H * 0.5), rng.uniform(40, 160)
        yy, xx = np.ogrid[:H, :W]
        bg += rng.uniform(-18, 18) * np.exp(-((xx - x) ** 2 + (yy - y) ** 2) / (2 * r * r))[..., None]
    return bg + rng.normal(0, 3, bg.shape)


def rows_of_people(rng, n, start_id=0, far=2.6, near=1.0, walking=1.0):
    """People in rows seen by a camera above head height (balcony, CCTV):
    the horizon is above the frame, so far rows show over near ones. Row
    distances run from `far` to `near`; a row at distance d holds people
    1/d as tall, and proportionally more of them fit."""
    rows = max(1, int(round(np.sqrt(n / 3.2))))
    ds = np.linspace(far, near, rows)
    counts = np.floor(n * ds / ds.sum()).astype(int)
    counts[np.argsort(-ds)[: n - counts.sum()]] += 1
    horizon, K = -0.15 * H, 1.13 * H
    people = []
    pid = start_id
    for d, per in zip(ds, counts):
        height = 0.45 * K / d
        foot = horizon + K / d
        spacing = W / per
        # A row moves as a group (people can't walk through someone at the
        # same depth); rows pass each other, people shuffle a little.
        row_amp = walking * rng.uniform(0.3, 1.2) * spacing * (1 if rng.random() < 0.5 else -1)
        row_period, row_phase = rng.uniform(5, 9), rng.uniform(0, 2 * np.pi)
        for i in range(per):
            x0 = (i + 0.5 + rng.uniform(-0.15, 0.15)) * spacing
            p = Person(rng, pid, height * rng.uniform(0.93, 1.07), foot + rng.uniform(-0.01, 0.01) * height, x0, row_amp, row_period, row_phase)
            p.shuffle = (rng.uniform(0, 0.25) * spacing, rng.uniform(2, 4), rng.uniform(0, 2 * np.pi))
            people.append(p)
            pid += 1
    return people


def sun_layer(t, strength=1.0):
    """Light added by a low sun at the upper left, drifting: glow, rays, flare."""
    sx, sy = W * (0.18 + 0.03 * t / SECONDS), H * 0.08
    yy, xx = np.mgrid[:H, :W].astype(np.float32)
    dx, dy = xx - sx, yy - sy
    d = np.sqrt(dx * dx + dy * dy) + 1
    glow = 255 * 1.6 * np.exp(-d / 140) + 255 * 0.45 * np.exp(-d / 520)
    angle = np.arctan2(dy, dx)
    rays = sum(np.cos(k * angle + p) ** 40 for k, p in [(7, 0.3 + 0.2 * t), (11, 1.1 - 0.15 * t), (5, 2.0)])
    glow += 255 * 0.5 * rays * np.exp(-d / 420)
    flare = np.zeros_like(glow)
    for k, r, a in [(0.55, 38, 0.35), (0.8, 22, 0.5), (1.15, 60, 0.25), (1.4, 16, 0.6)]:
        fx, fy = sx + (W / 2 - sx) * 2 * k, sy + (H / 2 - sy) * 2 * k
        flare += 255 * a * np.exp(-(((xx - fx) ** 2 + (yy - fy) ** 2) / (2 * r * r)))
    return strength * (glow + flare)[..., None] * np.array([1.0, 0.92, 0.75])


def render(scene, seed=7):
    rng = np.random.default_rng(seed)
    bg = background(rng)
    occluders = []  # (x0, y0, x1, y1, colour, kind) in front of everyone, t -> rect
    sun = 0.0
    blur = 0.0  # exposure time (s) for motion blur
    dark = 0.0  # light level of a dim scene (1 = normal)
    if scene == 'few':
        people = []
        for k, (x0, amp, foot, hgt) in enumerate([(380, 220, 640, 470), (380, -220, 660, 500), (900, 200, 650, 450), (900, -200, 670, 480), (640, 0, 560, 300)]):
            people.append(Person(rng, k, hgt, foot, x0, amp, 4, 0))
    elif scene == 'crowd100':
        people = rows_of_people(rng, 120)
    elif scene == 'blocking':
        people = rows_of_people(rng, 30, far=1.8)
        occluders = [
            lambda t: (int(-500 + 330 * t), int(H * 0.34), int(-500 + 330 * t + 420), int(H * 0.92), (175, 40, 38)),  # bus
            lambda t: (300, 0, 345, H, (90, 86, 80)),  # pillar
            lambda t: (930, 0, 990, H, (90, 86, 80)),  # pillar
            lambda t: (0, int(H * 0.8), W, H, (60, 66, 72)),  # barrier hiding the shins
        ]
    elif scene == 'sun':
        people = rows_of_people(rng, 30, far=1.8)
        sun = 1.0
    elif scene == 'half':
        people = []
        for k in range(4):  # front: waist-up (feet below the frame) and heads cut at the top
            cut_head = k % 2 == 1
            height = H * (1.45 if cut_head else 1.15)
            foot = H * (1.42 if cut_head else 1.4)
            people.append(Person(rng, k, height, foot, (k + 0.5) * W / 4, rng.uniform(-50, 50), rng.uniform(5, 8), rng.uniform(0, 6)))
        for k in range(4, 8):  # behind, half out of the frame at the sides
            side = -0.02 * W if k % 2 else 1.02 * W
            people.append(Person(rng, k, H * rng.uniform(0.55, 0.7), H * rng.uniform(0.78, 0.86), side, rng.uniform(40, 90), rng.uniform(4, 8), rng.uniform(0, 6)))
    elif scene == 'fast':
        people = []
        for k in range(6):
            height = H * rng.uniform(0.42, 0.62)
            foot = H * rng.uniform(0.86, 0.98)
            period = rng.uniform(1.1, 1.8)  # one run across and back
            amp = rng.uniform(330, 480)
            p = Person(rng, k, height, foot, W / 2 + rng.uniform(-80, 80), amp * (1 if k % 2 else -1), period, rng.uniform(0, 6))
            if k % 3 == 0:
                p.jump = (0.3 * height, rng.uniform(0.6, 0.9), rng.uniform(0, 3))
            people.append(p)
        blur = 1 / 60
    elif scene == 'dark':
        people = rows_of_people(rng, 12, far=1.5)
        dark = 0.22
    elif scene == 'darkcrowd':
        people = rows_of_people(rng, 40, far=2.0)
        dark = 0.22
    elif scene == 'everything':
        people = rows_of_people(rng, 100)
        people += [Person(rng, 100 + k, H * 1.3, H * 1.45, (k + 0.5) * W / 4, rng.uniform(-60, 60), 6, rng.uniform(0, 6)) for k in range(4)]
        occluders = [
            lambda t: (int(-500 + 330 * t), int(H * 0.45), int(-500 + 330 * t + 380), int(H * 0.95), (40, 70, 160)),
            lambda t: (620, 0, 660, H, (90, 86, 80)),
        ]
        sun = 0.8
    else:
        raise SystemExit(f'unknown scene {scene}')
    people.sort(key=lambda p: p.foot)  # far first

    frames, truth = [], []
    noise_rng = np.random.default_rng(seed + 1)
    for f in range(FPS * SECONDS):
        t = f / FPS
        owner = np.full((H, W), -1, np.int32)
        spots = [p.place(t) for p in people]
        # Motion blur: the average of the scene over the exposure.
        subs = [t + (k / 4 - 0.5) * blur for k in range(5)] if blur else [t]
        img = np.zeros((H, W, 3), np.float32)
        for ts in subs:
            layer = bg.copy()
            for p in people:
                px, py = p.place(ts)
                ax0, ay0, ax1, ay1 = max(px, 0), max(py, 0), min(px + p.w, W), min(py + p.h, H)
                if ax1 <= ax0 or ay1 <= ay0:
                    continue
                m = p.mask[ay0 - py:ay1 - py, ax0 - px:ax1 - px]
                sl = (slice(ay0, ay1), slice(ax0, ax1))
                layer[sl] = layer[sl] * (1 - m[..., None]) + p.tile[ay0 - py:ay1 - py, ax0 - px:ax1 - px] * m[..., None]
                if ts == subs[len(subs) // 2]:
                    owner[sl][m > 0.5] = p.id
            img += layer / len(subs)
        for occ in occluders:
            x0, y0, x1, y1, colour = occ(t)
            x0, x1 = max(0, x0), min(W, x1)
            if x1 > x0:
                img[y0:y1, x0:x1] = np.array(colour) * (0.9 + 0.1 * np.linspace(0, 1, y1 - y0))[:, None, None]
                owner[y0:y1, x0:x1] = -2
        if sun:
            light = sun_layer(t, sun)
            img = img * (1 + 0.35 * sun) + light  # exposure lifted by the sun, then the glare
            img = 255 * (1 - np.exp(-img / 255 * 1.1)) / (1 - np.exp(-1.1))  # soft highlight roll-off
        if dark:
            # A dim room through a phone camera: little light (shadows sink
            # into black), then sensor noise, mostly shot noise, and 8 bits.
            v = dark * (np.clip(img, 0, 255) / 255) ** 1.3
            v += noise_rng.normal(0, 1, v.shape) * (0.008 + 0.03 * np.sqrt(v))
            img = 255 * v
        frames.append(np.clip(img, 0, 255).astype(np.uint8))
        people_truth = []
        for p, (px, py) in zip(people, spots):
            kp = p.kp + [px, py]
            g = np.round(kp).astype(int)
            inside = (g[:, 0] >= 0) & (g[:, 0] < W) & (g[:, 1] >= 0) & (g[:, 1] < H)
            seen = np.zeros(17, bool)
            seen[inside] = owner[g[inside, 1], g[inside, 0]] == p.id
            people_truth.append({'id': p.id, 'kp': [[round(float(x), 1), round(float(y), 1), int(v)] for (x, y), v in zip(kp, seen)], 'h': round(float(p.height), 1)})
        truth.append(people_truth)
    return frames, truth


def write(scene, out):
    frames, truth = render(scene)
    video = out / f'{scene}.mjpeg'
    proc = subprocess.Popen(['ffmpeg', '-v', 'error', '-y', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
                             # 4:2:0, which Chrome's fake camera can play (tests/crowd-scene.cjs)
                             '-c:v', 'mjpeg', '-pix_fmt', 'yuvj420p', '-q:v', '3', '-f', 'mjpeg', str(video)], stdin=subprocess.PIPE)
    for f in frames:
        proc.stdin.write(f.tobytes())
    proc.stdin.close()
    proc.wait()
    json.dump({'width': W, 'height': H, 'fps': FPS, 'frames': truth}, open(out / f'{scene}.json', 'w'))
    Image.fromarray(frames[len(frames) // 2]).save(out / f'{scene}.jpg', quality=88)
    seen = np.mean([sum(sum(v for *_, v in p['kp']) >= 6 for p in fr) for fr in truth])
    print(f'{scene}: {len(truth[0])} people, {seen:.0f} visible on average -> {video}', flush=True)


if __name__ == '__main__':
    out = Path(sys.argv[1]).resolve()
    out.mkdir(parents=True, exist_ok=True)
    for scene in sys.argv[2:] or ['few', 'crowd100', 'blocking', 'sun', 'half', 'everything']:
        write(scene, out)
