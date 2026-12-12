"""Builds apps_intro.json for GRPO: APPS train, introductory, call-based problems (data only; no code from the
dataset is run). Drops problems that overlap HumanEval (same function name, or any
10-word run of the question found in a HumanEval prompt), quoted-string LeetCode inputs (the stored outputs were
computed with the quotes in), very long questions, starters that read input() and very large tests.
usage: apps_build.py APPS_TRAIN_JSONL HUMANEVAL_PARQUET OUT_JSON"""
import json, os, re, sys
import pyarrow.parquet as pq
he = pq.read_table(sys.argv[2]).to_pylist()
he_names = {r["entry_point"].lower() for r in he}
words = lambda s: re.findall(r"[a-z0-9]+", s.lower())
he_grams = {tuple(w[i:i + 10]) for r in he for w in [words(r["prompt"])] for i in range(len(w) - 9)}


def strings(x):
    if isinstance(x, str):
        yield x
    elif isinstance(x, list):
        for y in x:
            yield from strings(y)
    elif isinstance(x, dict):
        for y in x.values():
            yield from strings(y)


drop, cands = {}, []
for line in open(sys.argv[1]):
    r = json.loads(line)
    if r["difficulty"] != "introductory":
        continue
    try:
        io = json.loads(r["input_output"])
    except Exception:
        continue
    fn = io.get("fn_name")
    if not fn or not io.get("inputs") or len(io["inputs"]) != len(io.get("outputs", [])):
        continue
    tests = [[a, o] for a, o in zip(io["inputs"], io["outputs"]) if isinstance(a, list)][:8]
    w = words(r["question"])
    why = ("humaneval name" if fn.lower() in he_names else
           "humaneval text" if any(tuple(w[i:i + 10]) in he_grams for i in range(len(w) - 9)) else
           "quoted strings" if any(re.fullmatch(r'\s*".*"\s*', s, re.S) for s in strings(io["inputs"])) else
           "long question" if len(r["question"]) > 2500 else
           "reads input" if "input(" in (r["starter_code"] or "") else
           "big tests" if not tests or len(json.dumps(tests)) > 8000 else None)
    if why:
        drop[why] = drop.get(why, 0) + 1
        continue
    cands.append({"id": r["id"], "url": r["url"], "q": r["question"].strip(), "starter": (r["starter_code"] or "").strip(),
                  "fn": fn, "tests": tests})
print("candidates", len(cands), "dropped", drop, flush=True)

json.dump(cands, open(sys.argv[3], "w"))
print("wrote", sys.argv[3], os.path.getsize(sys.argv[3]) // 1024, "KB")
