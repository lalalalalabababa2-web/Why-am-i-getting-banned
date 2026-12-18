"""Download the Free Fire match-frame dataset and write data.yaml for training.

Source: huggingface.co/datasets/amer224/freefire-realgame-ds (ff-dataset-v2.tar.gz)
About 8,200 frames at 640x360 cut from 17 YouTube matches, YOLO-format labels:
  0 enemy_body, 1 enemy_head
The head boxes in this set are the top slice of each body box, so they cover
head plus shoulders rather than the head alone.
"""

import shutil
import tarfile
import urllib.request
from pathlib import Path

URL = ("https://huggingface.co/datasets/amer224/freefire-realgame-ds/"
       "resolve/main/ff-dataset-v2.tar.gz")
HERE = Path(__file__).resolve().parent
DATA = HERE / "datasets"
ROOT = DATA / "freefire"


def main():
    DATA.mkdir(exist_ok=True)
    archive = DATA / "ff-dataset-v2.tar.gz"
    if not archive.exists():
        print(f"downloading {URL} (106 MB)")
        tmp = archive.with_suffix(".part")
        with urllib.request.urlopen(URL) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f, 1 << 20)
        tmp.rename(archive)

    if not (ROOT / "images" / "train").is_dir():
        print("extracting")
        with tarfile.open(archive) as t:
            t.extractall(DATA, filter="data")  # archive holds dataset/...
        shutil.rmtree(ROOT, ignore_errors=True)
        (DATA / "dataset").rename(ROOT)
    # Stale caches from the uploader's machine point at their paths.
    for c in (ROOT / "labels").glob("*.cache"):
        c.unlink()

    yaml = HERE / "data.yaml"
    yaml.write_text(
        f"path: {ROOT}\n"
        "train: images/train\n"
        "val: images/val\n"
        "names: {0: enemy_body, 1: enemy_head}\n")
    n_train = len(list((ROOT / "images" / "train").glob("*.jpg")))
    n_val = len(list((ROOT / "images" / "val").glob("*.jpg")))
    print(f"ready: {n_train} train, {n_val} val -> {yaml}")


if __name__ == "__main__":
    main()
