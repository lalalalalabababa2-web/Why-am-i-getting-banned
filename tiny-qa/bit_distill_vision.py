"""Picture prompts for the distillation run (bit_distill_kaggle.py, DEST/vision.txt rows of them): the teacher,
Qwen4-35B-A3B with its own vision projector, looks at each picture and answers; Bit learns from its answers with its
vision tower on.

    python3 -I bit_distill_vision.py MIX_PKL OUT.jsonl [N]

MIX_PKL is the general picture mix bit_vision_heal.py prep made (The Cauldron's training subsets: TQA, ScienceQA,
IconQA, A-OKVQA, ChartQA, VQAv2, DocVQA, TextCaps, diagram descriptions). Added to it: AI2D's training split (The
Cauldron's ai2d), asked the way the benchmark asks AI2D, and "describe this picture" prompts on some of the mix's
pictures, so the teacher's longer answers are in it too. Every picture whose 16x16 average hash is within 6 bits of
an AI2D test picture's is dropped: AI2D's test pictures are never trained on.

Each line: {"src", "q", "img" (base64 JPEG, at most 640 pixels a side), "max_tokens"}.
"""
import base64
import collections
import json
import os
import pickle
import random
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_ai2d_data as A  # noqa: E402
from bit_vision_heal import shrink  # noqa: E402

N = 2400
AI2D, PER_SRC, DESCRIBE = 600, 240, 0.15
MAXPX = 640
DESCRIBE_Q = ("Describe this picture in detail.", "What is shown in this picture?", "Explain what this picture shows.",
              "Describe what you see here.")


def main(mix_pkl, out, n=N):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    rnd = random.Random(41)
    test = []
    for repo, f in A.TEST:
        test += pq.read_table(hf_hub_download(repo, f, repo_type="dataset"), columns=["image"]).to_pylist()
    import numpy as np
    bits = lambda h: np.frombuffer(h.to_bytes(32, "little"), np.uint8)
    th = np.stack([bits(h) for h in {A.ahash(r["image"]["bytes"]) for r in test}])
    print(len(th), "AI2D test pictures hashed", flush=True)
    near = lambda b: np.unpackbits(th ^ bits(A.ahash(b)), axis=1).sum(1).min() <= 6

    rows, dropped = [], 0
    ai2d = []
    for r in pq.read_table(hf_hub_download(*A.TRAIN, repo_type="dataset")).to_pylist():
        b = r["images"][0]["bytes"]
        if near(b):
            dropped += 1
            continue
        for t in r["texts"]:
            m = A.QA.match(t["user"].strip())
            if not m:
                continue
            opts = [o.split(". ", 1)[-1].strip() for o in m.group(2).strip().split("\n")]
            if len(opts) > 4:
                continue
            q = (m.group(1).strip() + "\n" + "".join(f"{'ABCD'[i]}. {o}\n" for i, o in enumerate(opts))
                 + "Answer with the option's letter from the given choices directly.")
            ai2d.append({"src": "ai2d", "q": q, "b": b})
    rnd.shuffle(ai2d)
    rows += ai2d[:AI2D]

    mix = pickle.load(open(mix_pkl, "rb"))
    rnd.shuffle(mix)
    by = collections.defaultdict(list)
    for r in mix:
        by[r["src"]].append(r)
    for src, rs in sorted(by.items()):
        for r in rs[:PER_SRC]:
            if near(r["img"]):
                dropped += 1
                continue
            q = rnd.choice(DESCRIBE_Q) if rnd.random() < DESCRIBE else r["q"]
            rows.append({"src": src if q == r["q"] else "describe", "q": q, "b": r["img"]})
    rnd.shuffle(rows)
    rows = rows[:n]
    with open(out, "w") as f:
        for r in rows:
            mt = 512 if r["src"] in ("describe", "textcaps", "diagram_image_to_text") else 256
            f.write(json.dumps({"src": r["src"], "q": r["q"], "max_tokens": mt,
                                "img": base64.b64encode(shrink(r["b"], MAXPX)).decode()}) + "\n")
    print(dict(collections.Counter(r["src"] for r in rows)), f"{dropped} pictures dropped as too close to an AI2D test "
          f"picture -> {out} ({os.path.getsize(out) / 1e6:.0f} MB)")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else N)
