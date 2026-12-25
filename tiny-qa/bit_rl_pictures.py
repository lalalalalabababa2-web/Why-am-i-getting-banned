"""Picture questions with checkable answers for the RL round (bit_grpo_kaggle.py, kind "picture").

    python3 -I bit_rl_pictures.py MIX_PKL OUT.jsonl

MIX_PKL is the picture mix bit_vision_heal.py prep made (The Cauldron's training subsets, with their answers): TQA,
ScienceQA, IconQA and A-OKVQA as multiple choice; ChartQA, DocVQA, VQAv2 and IconQA's open questions as short answers.
Added to it: AI2D's training split, asked the way the benchmark asks AI2D. Every picture whose 16x16 average hash is
within 6 bits of an AI2D test picture's is dropped, and so is a picture that repeats one of the held-out rows'.

Each line: {"src", "q", "img" (base64 JPEG, at most 640 pixels a side)} and either {"options", "answer" (index)} or
{"answers" (accepted texts)}. The first DEV lines have "dev": true: never trained on, the run's own picture check.
"""
import base64
import collections
import json
import os
import pickle
import random
import re
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_ai2d_data as A  # noqa: E402
from bit_vision_heal import shrink  # noqa: E402

SIZES = {"ai2d": 1000, "tqa": 350, "scienceqa": 300, "iconqa": 300, "aokvqa": 250, "chartqa": 250, "docvqa": 250, "vqav2": 100}
DEV, MAXPX = 100, 640
LETTER_ASK = "Answer with the option's letter from the given choices directly."
CHOICES = re.compile(r"^(.*?)\nChoices:\n(.*?)\nAnswer with the letter\.?\s*$", re.S)


def choice(q, opts, a):
    return {"q": q + "\n" + "".join(f"{'ABCDE'[i]}. {o}\n" for i, o in enumerate(opts)) + LETTER_ASK, "options": opts, "answer": a}


def parse(r):
    """One mix row as a checkable question, or None."""
    q, a = r["q"].strip(), r["a"].strip()
    m = CHOICES.match(q)
    if m:
        opts = [re.sub(r"^[A-E]\.\s*", "", o).strip().rstrip(".") for o in m.group(2).strip().split("\n")]
        g = re.match(r"Answer:\s*([A-E])\b", a)
        if not g or not 2 <= len(opts) <= 5 or "ABCDE".index(g.group(1)) >= len(opts) or len(set(opts)) < len(opts):
            return None
        return choice(m.group(1).split("Question:", 1)[-1].strip(), opts, "ABCDE".index(g.group(1)))
    if r["src"] == "aokvqa":
        if "\nOptions:" not in q:
            return None
        opts = [o.strip() for o in q.split("\nOptions:")[1].strip().rstrip(".").split(", ")]
        g = re.sub(r"^Answer:\s*", "", a.split("\n")[0]).strip().rstrip(".").lower()
        low = [o.lower() for o in opts]
        if len(opts) != 4 or low.count(g) != 1:
            return None
        return choice(q.split("\n")[0].strip(), opts, low.index(g))
    a = a.rstrip(".").strip()
    if r["src"] in ("chartqa", "docvqa", "vqav2", "iconqa") and a and "\n" not in a and len(a.split()) <= 5:
        return {"q": q.split("\n")[0].strip() + "\nAnswer in a few words.", "answers": [a]}
    return None


def main(mix_pkl, out):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    rnd = random.Random(53)
    bits = lambda h: np.frombuffer(h.to_bytes(32, "little"), np.uint8)
    test = [r for repo, f in A.TEST
            for r in pq.read_table(hf_hub_download(repo, f, repo_type="dataset"), columns=["image"]).to_pylist()]
    TH = np.stack([bits(h) for h in {A.ahash(r["image"]["bytes"]) for r in test}])
    near = lambda h, T: len(T) and np.unpackbits(T ^ bits(h), axis=1).sum(1).min() <= 6
    print(len(TH), "AI2D test pictures hashed", flush=True)

    by, dropped = collections.defaultdict(list), 0
    for r in pq.read_table(hf_hub_download(*A.TRAIN, repo_type="dataset")).to_pylist():
        for t in r["texts"]:
            m, g = A.QA.match(t["user"].strip()), re.fullmatch(r"Answer:\s*([A-D])\.?", t["assistant"].strip())
            if not m or not g:
                continue
            opts = [re.sub(r"^[A-D]\.\s*", "", o).strip() for o in m.group(2).strip().split("\n")]
            if len(opts) <= 4 and "ABCD".index(g.group(1)) < len(opts):
                by["ai2d"].append(choice(m.group(1).strip(), opts, "ABCD".index(g.group(1))) | {"b": r["images"][0]["bytes"]})
    for r in pickle.load(open(mix_pkl, "rb")):
        p = parse(r)
        if p:
            by[r["src"]].append(p | {"b": r["img"]})
    rows = []
    for src, n in SIZES.items():
        rnd.shuffle(by[src])
        kept, pics = [], set()
        for r in by[src]:
            h = A.ahash(r["b"])
            if h in pics:                                  # one question a picture
                continue
            if near(h, TH):
                dropped += 1
                continue
            pics.add(h)
            kept.append(r | {"src": src, "h": h})
            if len(kept) == n:
                break
        rows += kept
    rnd.shuffle(rows)
    dev, rest = rows[:DEV], rows[DEV:]
    DH = np.stack([bits(r["h"]) for r in dev])
    train = [r for r in rest if not near(r["h"], DH)]
    with open(out, "w") as f:
        for i, r in enumerate(dev + train):
            d = {k: r[k] for k in ("src", "q", "options", "answer", "answers") if k in r}
            f.write(json.dumps(d | ({"dev": True} if i < DEV else {}) |
                               {"img": base64.b64encode(shrink(r["b"], MAXPX)).decode()}) + "\n")
    print("train", dict(collections.Counter(r["src"] for r in train)), "| held out", dict(collections.Counter(r["src"] for r in dev)),
          f"| {dropped} dropped as close to an AI2D test picture, {len(rest) - len(train)} as close to a held-out one",
          f"| {os.path.getsize(out) / 1e6:.0f} MB")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
