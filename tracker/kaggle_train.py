"""Train the Fast model on a Kaggle GPU (a free T4): about 40 rounds in 20 minutes, against 12 minutes
a round on a 4-core CPU. This is how v3 (weights/bot_head_v3.pt) was made.

Make a private Kaggle dataset holding three files:
    bot_data.bin     tar of datasets/bot_v3/{images,labels}/{train,val} and datasets/bot_val2,
                     named .bin so Kaggle keeps it as one file (it unpacks .tar and .zip, and copying
                     17,000 unpacked files out of its input folder took 11 minutes)
    overlay_aug.py   from this folder
    start.pt         the weights to start from (v3 started from weights/bot_head_v2.pt)

    cd datasets && find bot_v3/images/train bot_v3/images/val bot_val2/images/val -name '*.jpg' > l.txt
    find bot_v3/labels/train bot_v3/labels/val bot_val2/labels/val -name '*.txt' >> l.txt
    tar --hard-dereference -cf bot_data.bin -T l.txt

(--hard-dereference: the two check sets share files as links, and unpacked on Kaggle those came
out empty, so v3's rounds were picked on the 435 pictures that did load.)

Then run this file as a Kaggle script with a GPU and internet on, and that dataset added. It writes
runs/fast/weights/best.pt (the round that scored best on the 1,260-frame check set, data_val2.yaml)
and scores.json, which compares it with start.pt. Export it with export_android.py.
"""

import glob
import json
import os
import subprocess
import sys
import tarfile
import time

HOURS = 0.55  # training time; the number of rounds follows from it (about 28 s each on a T4)

T0 = time.time()


def log(*a):
    print(f"[{(time.time() - T0) / 60:5.1f} min]", *a, flush=True)


subprocess.run([sys.executable, "-m", "pip", "install", "-q", "ultralytics==8.4.247"], check=True)
blob = glob.glob("/kaggle/input/**/bot_data.bin", recursive=True)[0]
src = os.path.dirname(blob)
DATA = "/tmp/data"
with tarfile.open(blob) as t:
    t.extractall(DATA)
log("data ready:", len(glob.glob(DATA + "/bot_v3/images/train/*.jpg")), "training pictures")
sys.path.insert(0, src)

names = "names: {0: enemy_body, 1: enemy_head}\n"
with open("/tmp/train.yaml", "w") as f:
    f.write(f"path: {DATA}\ntrain: bot_v3/images/train\nval: bot_val2/images/val\n" + names)

from ultralytics import YOLO  # noqa: E402

import overlay_aug  # noqa: E402

overlay_aug.install(0.4)

OUT = "/kaggle/working"
start = os.path.join(src, "start.pt")
YOLO(start).train(
    data="/tmp/train.yaml", imgsz=480, epochs=60, time=HOURS,
    batch=32, workers=4, device=0, cache="ram",
    # From trained weights: no warm-up (it knocks the confidence off) and a low rate. A second run
    # from v3's own best at 0.0008 dipped and never caught up, so more rounds want a fresh start.
    optimizer="SGD", lr0=0.0015, lrf=0.1, warmup_epochs=0.0, close_mosaic=5, patience=12,
    project=OUT + "/runs", name="fast", exist_ok=True, plots=False,
)
log("training done")

best = OUT + "/runs/fast/weights/best.pt"
scores = {}
for tag, w in [("new", best), ("start", start)]:
    for sz in (480, 576):
        r = YOLO(w).val(data="/tmp/train.yaml", imgsz=sz, batch=32, device=0, plots=False, verbose=False)
        key = f"{tag} @{sz}"
        scores[key] = dict(P=round(float(r.box.mp), 3), R=round(float(r.box.mr), 3),
                           mAP50=round(float(r.box.map50), 3), mAP50_95=round(float(r.box.map), 3),
                           per_class=[round(float(x), 3) for x in r.box.ap50])
        log(key, scores[key])
with open(OUT + "/scores.json", "w") as f:
    json.dump(scores, f, indent=1)
