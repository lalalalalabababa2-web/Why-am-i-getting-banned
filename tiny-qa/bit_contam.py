"""Do any training prompts repeat a benchmark question?   python3 -I bit_contam.py TASKS.json [PICTURES.jsonl]

TASKS.json: {kind: [task, ...]} from bit_grpo_kaggle.py's GRPO_DUMP, or a prompts.jsonl of {"kind", "msgs"} lines.
For each question of every test bench_llama.py runs: a hit when more than half of its 10-word runs appear in the training
text; a question under 10 words is a hit when it appears there whole, as a run of words. The held-out claims also count
when a training claim says the same thing, and pictures when a training question has an AI2D test question's words and
its options (the pictures themselves are compared when bit_rl_pictures.py builds the file)."""
import json
import os
import re
import sys

args = sys.argv[1:]
sys.argv = ["bench_llama.py", "http://x", "x", os.environ.get("CONTAM_TMP", "/tmp/contam"), "nq"]
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bench_llama as BL  # noqa: E402

W = lambda s: re.findall(r"\w+", s.lower())
RUN = 10
# each test's question text (not its answer: a shared answer like "1945" is no overlap)
TEXT = {"nq": lambda x: x["question"], "claims": lambda x: x[0], "grammar": lambda x: x["src"].split(":", 1)[-1],
        "translate": lambda x: x["ask"].split("\n")[1], "humaneval": lambda x: x["prompt"], "gsm8k": lambda x: x[0],
        "ai2d": lambda x: x["question"] + " " + " ".join(x["options"])}


def texts(path):
    if path.endswith(".jsonl"):
        for line in open(path):
            d = json.loads(line)
            yield d["q"] if "q" in d else "\n".join(m["content"] for m in d["msgs"])
    else:
        for rows in json.load(open(path)).values():
            for d in rows:
                yield d["q"] if "q" in d else "\n".join(m["content"] for m in d["msgs"])


def main():
    qs = {}
    for t in TEXT:
        qs[t] = []
        for it in BL.items(t):
            x = TEXT[t](it)
            qs[t].append(W(x))
    want = {n: set() for n in range(1, RUN + 1)}           # only the runs some question has, so memory stays small
    for ws in qs.values():
        for w in ws:
            n = min(RUN, len(w))
            want[n].update(tuple(w[i:i + n]) for i in range(len(w) - n + 1))
    seen, count = set(), 0
    for p in args:
        for x in texts(p):
            count += 1
            w = W(x)
            for n, s in want.items():
                if s:
                    seen.update(g for g in (tuple(w[i:i + n]) for i in range(len(w) - n + 1)) if g in s)
    print(count, "training prompts")
    for t, ws in qs.items():
        hits = []
        for w in ws:
            n = min(RUN, len(w))
            g = [tuple(w[i:i + n]) for i in range(len(w) - n + 1)]
            if n and sum(x in seen for x in g) / len(g) > 0.5:
                hits.append(" ".join(w)[:110])
        print(f"{t}: {len(ws)} questions, {len(hits)} in the training prompts", *hits[:12], sep="\n   ")


main()
