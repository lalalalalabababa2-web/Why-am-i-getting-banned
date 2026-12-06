"""Picture training set for Bit 2B Liquid built around AI2D's TRAINING split (The Cauldron's ai2d subset), asked the
way the benchmark asks AI2D, plus the general picture mix that bit_vision_heal.py prep made.

AI2D's test pictures must never be trained on: every training picture whose 16x16 average hash is within 6 bits of
any AI2D test picture's is dropped (on the current data: none identical, 5 near).

    python3 bit_ai2d_data.py OUT_PKL [MIX_PKL] [MIX_N]

    OUT_PKL  the training set (a pickle of {"src", "q", "a", "img"} rows, the format bit_vision_heal.py trains on)
    MIX_PKL  an earlier train.pkl whose first MIX_N rows are mixed in (charts, documents, photos, science)
"""
import io
import os
import pickle
import random
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bit_vision_heal import shrink  # noqa: E402

TRAIN = ("HuggingFaceM4/the_cauldron", "ai2d/train-00000-of-00001-2ce340398c113b79.parquet")
TEST = [("lmms-lab/ai2d", "data/test-00000-of-00002.parquet"), ("lmms-lab/ai2d", "data/test-00001-of-00002.parquet")]
QA = re.compile(r"Question: (.*?)\nChoices:\n(.*?)\nAnswer with the letter\.?\s*$", re.S)


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def ahash(b):
    from PIL import Image
    im = Image.open(io.BytesIO(b)).convert("L").resize((16, 16), Image.BILINEAR)
    px = list(im.tobytes())
    m = sum(px) / len(px)
    return sum(1 << i for i, v in enumerate(px) if v > m)


def build(out, mix=None, mix_n=0):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    test = []
    for repo, f in TEST:
        test += pq.read_table(hf_hub_download(repo, f, repo_type="dataset"), columns=["image"]).to_pylist()
    th = list({ahash(r["image"]["bytes"]) for r in test})
    tr = pq.read_table(hf_hub_download(*TRAIN, repo_type="dataset")).to_pylist()
    rows, dropped, bad = [], 0, 0
    for r in tr:
        b = r["images"][0]["bytes"]
        x = ahash(b)
        if min(bin(x ^ y).count("1") for y in th) <= 6:
            dropped += 1
            continue
        img = shrink(b, 768)
        for t in r["texts"]:
            m = QA.match(t["user"].strip())
            a = re.fullmatch(r"Answer:\s*([A-D])\.?", t["assistant"].strip())
            if not m or not a:
                bad += 1
                continue
            opts = [re.sub(r"^[A-D]\.\s*", "", o).strip() for o in m.group(2).strip().split("\n")]
            if len(opts) > 4 or "ABCD".index(a.group(1)) >= len(opts):
                bad += 1
                continue
            q = (m.group(1).strip() + "\n" + "".join(f"{'ABCD'[i]}. {o}\n" for i, o in enumerate(opts))
                 + "Answer with the option's letter from the given choices directly.")
            rows.append({"src": "ai2d", "q": q, "a": a.group(1), "img": img})
    log(f"AI2D train: {len(rows)} questions on {len(tr) - dropped} pictures; {dropped} pictures dropped as too close "
        f"to a test picture; {bad} questions not in the usual form")
    if mix:
        extra = pickle.load(open(mix, "rb"))[:mix_n]
        log(f"+ {len(extra)} rows of the general picture mix")
        rows += extra
    random.Random(5).shuffle(rows)
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    pickle.dump(rows, open(out, "wb"))
    log(f"{len(rows)} training examples -> {out}")


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None, int(sys.argv[3]) if len(sys.argv) > 3 else 0)
