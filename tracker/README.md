# Free Fire head tracker

A small YOLO11n detector, fine-tuned on Free Fire match footage, that finds enemy heads and
bodies, plus a script that tracks them across frames with a numbered ID per enemy. It runs on a
recording, a screenshot, or a live part of your screen.

| | |
|---|---|
| Model | YOLO11n (Ultralytics), 2 classes: `enemy_body`, `enemy_head` |
| Input size | 416 px |
| Language | Python 3.10+ |
| Runs on | macOS on Apple silicon (Apple GPU through `mps`), also Linux/Windows on CPU or CUDA |

## Setup (M3 Air)

```sh
cd tracker
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
```

The trained weights are in `weights/ff_head.pt`.

## Track

```sh
# a recording (screen-record a match on your phone, AirDrop it over)
python track.py --source match.mp4 --save match_tracked.mp4

# one screenshot
python track.py --source shot.jpg

# live: a region of your screen, x,y,width,height in screen points
python track.py --source screen --region 0,40,1280,720
```

- Heads are red with a dot at the center, and every box has an ID that stays with that enemy
  between frames. Add `--bodies` to draw body boxes too.
- `--conf` sets how sure the model has to be before it draws a box (default 0.35). Lower it if
  it misses enemies far away, and raise it if it boxes things that aren't players.
- Press `q` in the window to quit.
- For live mode, macOS asks once for Screen Recording permission for your terminal
  (System Settings → Privacy & Security → Screen Recording). To get the game on screen, use
  iPhone Mirroring (macOS 15 or later with an iPhone) or an Android emulator window.
  Keep the preview window outside the captured region, otherwise it captures itself.

## Train it yourself

```sh
python get_data.py     # downloads the dataset (106 MB) and writes data.yaml
python train.py        # uses the Apple GPU on an M-series Mac
```

On the M3, `train.py` uses the Apple GPU and should be several times faster than the 4-core CPU
the shipped weights were trained on. `--epochs` and `--imgsz` are the main knobs. The
best checkpoint is copied to `weights/ff_head.pt`.

## Data

[`amer224/freefire-realgame-ds`](https://huggingface.co/datasets/amer224/freefire-realgame-ds)
on Hugging Face: 7,003 training frames and 1,228 validation frames at 640×360, cut from 17
YouTube match videos, with one head box and one body box per labeled enemy.

Known limits:

- **Head boxes are loose.** In this dataset each head box is the top slice of its body box, so it
  covers the head and shoulders. The model learns the same thing: its red box is centered a
  little below the actual head.
- **Match footage only.** No lobby or wardrobe renders, so full-size character models like
  the lobby screen are out of its training data. Adding 30–50 labeled lobby screenshots would
  fix that.
- Some frames with two enemies label only one of them.
