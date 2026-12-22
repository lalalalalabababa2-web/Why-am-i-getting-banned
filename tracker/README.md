# Bot Train head tracker

A small YOLO11n detector, fine-tuned on match footage of the game, that finds enemy heads and
bodies, plus a script that tracks them across frames with a numbered ID per enemy. It runs on a
recording, a screenshot, or a live part of your screen.

**On the phone, use the Android app in [`../bottrain`](../bottrain)**: it runs this model on
the phone and draws the boxes over the game. Everything below is for training the model and
for running it on a computer.

| | |
|---|---|
| Model | YOLO11n (Ultralytics), 2 classes: `enemy_body`, `enemy_head`; v4 weights (shipped in the app) in `weights/bot_head_v4.pt`, older ones in `bot_head_v3.pt` and `bot_head_v2.pt` |
| Input size | v4 and v3: 480 px (the app feeds them 576×256 on the GPU, 512×224 on the CPU); v2: 416 px |
| Language | Python 3.10+ |
| Runs on | Android through the app; on a computer, Linux/Windows/macOS on CPU, CUDA or Apple GPU |

## Setup (computer)

```sh
cd tracker
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
```

The trained weights are in `weights/bot_head.pt`.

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

## Results

Scored on four whole matches neither model trained on (825 frames, 181 enemy bodies, 133 heads),
at 416 px:

| | mAP50 | bodies: mAP50 / found | heads: mAP50 / found |
|---|---|---|---|
| v1 (`get_data.py` labels, 9 epochs) | 0.114 | 0.227 / – | 0.001 / – |
| v2 (`autolabel.py` labels, 20 epochs) | 0.382 | 0.495 / 65% | 0.268 / 28% |

**v3** is v2 trained on more: the v3 frames (`autolabel_v3.py`), screenshots from the
phone itself (`add_screens.py`), and the app's own boxes drawn onto 40% of the pictures
(`overlay_aug.py`), because the phone's screen capture sees them. It trained 20 minutes on a
Kaggle T4 (`kaggle_train.py`, 43 rounds). Scored on the larger check set (`data_val2.yaml`:
1,260 frames from matches neither model trained on, 428 bodies, 297 heads), at 480 px:

| | mAP50 | precision | bodies mAP50 | heads mAP50 |
|---|---|---|---|---|
| v2 | 0.385 | 0.407 | 0.480 | 0.290 |
| v3 | 0.455 | 0.546 | 0.552 | 0.359 |

The higher precision means fewer boxes on things that aren't enemies. This check set is match
video from YouTube, not the phone, and its scores also picked v3's best round, so treat the gap
as a guide.

**v4** (shipped) fixes the labels. The old ones, made by a pose model, marked the player's own
legs under the store menu, the run and crouch buttons (drawn as little people), scoreboards,
loading art and painted ice walls as enemies, and missed many real players. `relabel.py` has four
opinions vote on every frame, and `label_review.json` holds about 4,300 boxes settled by eye: about
1,000 were not players. v4 is v3 trained 12 more rounds on that set (`build_v4.py`: 7,346 pictures,
including 1,532 match frames never used before), with the run and crouch buttons pasted in as
background (`overlay_aug.py`). About 3 hours on a 4-core CPU.

Scored with `score.py` on the same matches with corrected labels (401 bodies, 288 heads), counting
boxes the model is at least 30% sure of. 576 px is what the app's GPU mode uses:

| | mAP50 at 480 | mAP50 at 576 | bodies found / wrong, 576 | heads found / wrong, 576 |
|---|---|---|---|---|
| v2 | 0.642 | 0.684 | 325 / 86 | 110 / 51 |
| v3 | 0.686 | 0.709 | 350 / 78 | 135 / 70 |
| **v4** — shipped | **0.761** | **0.789** | **352 / 33** | **147 / 39** |

These numbers can't be compared with the tables above, which used the old labels. The gain is mostly
fewer wrong boxes: v3 boxed the run or crouch button about 40 times at 480 px, v4 two or three
times. Two limits: v4's own "wrong" boxes were looked at, and the ones that were real players the
labels had missed don't count for or against any model; and its best round was picked on these same
matches.

v1's head boxes cover head and shoulders, so they hardly overlap the tight heads in this test.
v2 finds far more bodies than heads (far away, facing away); the app marks the estimated head on
those with a dashed circle. v2 trained in 1.2 hours on a 4-core CPU.

## Train it yourself

```sh
python autolabel.py        # v2 data: 3.6 GB of match video -> ~14,000 frames labeled by a pose model
python train.py            # trains on data_v2.yaml; uses a GPU if there is one
python export_android.py   # weights/bot_head.pt -> the Android app's model
```

`--epochs` and `--imgsz` are the main knobs; a CUDA GPU or Apple silicon is several times faster
than the 4-core CPU the shipped weights were trained on. `python get_data.py` and
`python train.py --data data.yaml --name bot_head_v1` rebuild v1.

It saves a checkpoint every 500 training images (`--ckpt-every`) to
`runs/<name>/checkpoints/img_0000512.pt`, `img_0001008.pt`, … plus `latest.pt` (129 for the
v2 run). Each one loads like normal weights, e.g.
`python track.py --weights runs/bot_head_v2/checkpoints/latest.pt`, or goes into the app with
`python export_android.py --weights <checkpoint>`. At the end the best epoch is copied to
`weights/bot_head.pt`.

## Data (v2)

`autolabel.py` takes the 17 source videos (259 minutes, 720p) of
[`amer224/freefire-realgame-ds`](https://huggingface.co/datasets/amer224/freefire-realgame-ds),
one frame every 1.5 s plus frames 0.5 s before and after every frame with an enemy, and labels
them with YOLO11x-pose:

- every person it is at least 45% sure of becomes an `enemy_body`; below that the boxes were
  mostly HUD icons, effects and the player;
- the `enemy_head` box comes from the face keypoints, so it hugs the head;
- the player's own character is dropped: at the standard camera spot, and when the camera is
  close (aiming, Clash Squad rooms, round screens), where it is big and left of center.

It finds players half hidden behind cars, trees and walls, far away, crouching, and knocked down
crawling, which v1's labels mostly missed.

| | frames | enemy bodies | enemy heads |
|---|---|---|---|
| train | 3,243: 2,162 with enemies + 1,081 without | 2,449 | 1,825 |
| val (4 held-out matches) | 825 | 181 | 133 |

Known limits:

- **Teammates get boxed too.** To the labeler a teammate is just another player.
- **Tiny far-away enemies** and players inside gloo-wall effects are often missed.
- A few non-gameplay screens (outro, scoreboard, loading art) carry boxes.
- Your own screen recordings would help more than anything else: your phone's resolution and HUD.

## Data (v1)

`get_data.py` uses the dataset's published labels: 7,003 training and 1,228 validation frames at
640×360 with one head box and one body box per labeled box. **They mostly box the player, not
enemies:** 86% are the player's own character, which the game's third-person camera keeps at the
same spot every frame (center x 0.39–0.47, y 0.56–0.75, 25–56% of the frame tall). After removing
those and junk boxes, 1,087 enemies are left in 1,020 frames, and their head boxes cover head and
shoulders.
