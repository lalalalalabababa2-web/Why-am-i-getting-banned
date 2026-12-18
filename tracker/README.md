# Free Fire head tracker

A small YOLO11n detector, fine-tuned on Free Fire match footage, that finds enemy heads and
bodies, plus a script that tracks them across frames with a numbered ID per enemy. It runs on a
recording, a screenshot, or a live part of your screen.

**On the phone, use the Android app in [`../ffoverlay`](../ffoverlay)**: it runs this model on
the phone and draws the boxes over the game. Everything below is for training the model and
for running it on a computer.

| | |
|---|---|
| Model | YOLO11n (Ultralytics), 2 classes: `enemy_body`, `enemy_head` |
| Input size | 416 px |
| Language | Python 3.10+ |
| Runs on | Android through the app; on a computer, Linux/Windows/macOS on CPU, CUDA or Apple GPU |

## Setup (computer)

```sh
cd tracker
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
```

The trained weights are in `weights/ff_head.pt`.

## Track

```sh
# a recording (a screen recording of a match, copied to the computer)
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
python get_data.py         # downloads the dataset (106 MB), cleans the labels, writes data.yaml
python train.py            # uses the Apple GPU on an M-series Mac
python export_android.py   # weights/ff_head.pt -> the Android app's model
```

On a Mac with Apple silicon or a CUDA GPU, `train.py` uses the GPU and is several times faster
than the 4-core CPU the shipped weights were trained on. `--epochs` and `--imgsz` are the main knobs.

It saves a checkpoint every 500 training images (`--ckpt-every`) to
`runs/ff_head/checkpoints/img_0000512.pt`, `img_0001008.pt`, … plus `latest.pt`. Each one
loads like normal weights, e.g. `python track.py --weights runs/ff_head/checkpoints/latest.pt`.
At the end the best epoch is copied to `weights/ff_head.pt`.

## Data

[`amer224/freefire-realgame-ds`](https://huggingface.co/datasets/amer224/freefire-realgame-ds)
on Hugging Face: 7,003 training frames and 1,228 validation frames at 640×360, cut from 17
YouTube match videos, with one head box and one body box per labeled box.

**The labels as published mostly box the player, not enemies.** 86% of the "enemy" boxes are the
player's own character, which Free Fire's third-person camera keeps at the same spot every frame
(center x 0.39–0.47, y 0.56–0.75, 25–56% of the frame tall). `get_data.py` removes those, plus
oversized junk boxes (gloo walls, parachutes, results-screen lineups). What's left:

| | frames | enemy bodies | enemy heads |
|---|---|---|---|
| train (as used) | 3,020: all 1,020 with enemies + 2,000 without | 1,087 | 1,076 |
| val | 1,228 (231 with enemies) | 235 | 231 |

The frames without enemies mostly show the player alone, unlabeled, which teaches the model not
to box you. The 2,000 are a fixed random sample of the 5,983 available, so each epoch is
quicker.

Known limits:

- **Head boxes are loose.** In this dataset each head box is the top slice of its body box, so it
  covers the head and shoulders. The model learns the same thing: its red box is centered a
  little below the actual head.
- **Small set.** About 1,100 enemies to learn from. Your own labeled screenshots would help
  more than anything else.
- **Match footage only.** No lobby or wardrobe renders, so full-size character models like
  the lobby screen are out of its training data. Adding 30–50 labeled lobby screenshots would
  fix that.
- Some frames with two enemies label only one of them.
