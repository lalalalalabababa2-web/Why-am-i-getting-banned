"""Training mix for the CPU polish (bit_cpu_sft.py), built with the current model running in llama-server.

    python3 -I bit_cpu_sft_data.py URL OUT.jsonl

Training splits only, and nothing whose text is in a check set (Natural Questions dev, CoEdIT validation, Tatoeba
dev, GSM8K test, HumanEval, the 44 held-out claims):
  grammar    CoEdIT train corrections (the reference fix)
  translate  Tatoeba train pairs (a reference translation)
  facts      Natural Questions train: the model's own answer when it is right; "I don't know." for some it gets wrong
  maths      GSM8K train: the model's own right working (greedy, else the first right one of 3 samples)
  code       MBPP train: the model's own code that passes the tests (greedy, else the first of 2 samples)
  claims     ARC "<answer>, right?" claims the model answers right (keeps its yes/no habit)
Each line: {"kind", "msgs", "answer"}. Answers are saved as they come, so a stopped run carries on.
"""
import concurrent.futures as cf
import json
import os
import random
import sys
import threading

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bench_llama as L  # noqa: E402  (prompts, scoring, data loaders)

B = L.B
URL, OUT = "", ""          # set from the command line (or by a script that imports this)
SIZES = {"grammar": 300, "translate": 192, "facts": 420, "maths": 220, "code": 140, "claims": 80}
IDK_SHARE = 0.6            # "I don't know." lines per right facts line
dn = lambda x: " ".join(str(x).lower().split())


def ask(msgs, max_tokens, temp=0.0):
    body = {"messages": msgs, "temperature": temp, "max_tokens": max_tokens, "seed": random.randrange(1 << 30),
            "chat_template_kwargs": {"enable_thinking": False}}
    req = L.urllib.request.Request(URL + "/v1/chat/completions", json.dumps(body).encode(),
                                   {"Content-Type": "application/json"})
    with L.HTTP.open(req, timeout=7200) as r:
        c = json.load(r)["choices"][0]
    return L.answer_part(c["message"]["content"] or ""), c["finish_reason"] == "stop"


def dev_text():
    t = {dn(r["question"]) for r in L.ds_table("google-research-datasets/nq_open", "nq_open/", ("validation",))}
    for r in L.ds_jsonl("grammarly/coedit", "validation.jsonl"):
        if r["task"] == "gec":
            t |= {dn(r["src"].split(":", 1)[1]), dn(r["tgt"])}
    for l in L.LANGS:
        for r in L.ds_table("sentence-transformers/parallel-sentences-tatoeba", f"en-{l}/", ("dev",)):
            t |= {dn(r["english"]), dn(r["non_english"])}
    t |= {dn(q) for q, _ in B.gsm8k_items(10 ** 6)}
    t |= {dn(q) for q, _ in L.CLAIMS}
    return t


def tasks(seed=11, sizes=None):
    SIZES_ = sizes or SIZES
    rnd, DEV = random.Random(seed), dev_text()
    T = {}
    g = [r for r in L.ds_jsonl("grammarly/coedit", "train.jsonl") if r["task"] == "gec"]
    rnd.shuffle(g)
    T["grammar"] = []
    for r in g:
        i, x = (s.strip() for s in r["src"].split(":", 1))
        if dn(x) not in DEV and dn(r["tgt"]) not in DEV and len(x) < 600:
            T["grammar"].append({"kind": "grammar", "msgs": [{"role": "user", "content": L.GEC_ASK.format(i=i, x=x)}],
                                 "answer": r["tgt"].strip()})
    T["translate"] = []
    asks = ("Translate into {L}:\n{x}", "How do you say this in {L}?\n{x}", "Translate this to {L}: {x}")
    for l, Lang in L.LANGS.items():
        rows = [r for r in L.ds_table("sentence-transformers/parallel-sentences-tatoeba", f"en-{l}/", ("train",))
                if dn(r["english"]) not in DEV and dn(r["non_english"]) not in DEV]
        rnd.shuffle(rows)
        for to_en in (False, True):
            for r in rows[:12] if not to_en else rows[12:24]:
                x, y = (r["non_english"], r["english"]) if to_en else (r["english"], r["non_english"])
                a = rnd.choice(asks).format(L="English" if to_en else Lang, x=x) + "\nReply with only the translation."
                T["translate"].append({"kind": "translate", "msgs": [{"role": "user", "content": a}], "answer": y})
    nq = [r for r in L.ds_table("google-research-datasets/nq_open", "nq_open/", ("train",))
          if r["answer"] and dn(r["question"]) not in DEV and not L_HELD(r["question"])]
    rnd.shuffle(nq)
    T["facts"] = [{"kind": "facts", "q": r["question"], "answers": r["answer"],
                   "msgs": [{"role": "user", "content": f"{r['question'][:1].upper()}{r['question'][1:]}?\nAnswer in a few words."}]}
                  for r in nq[:SIZES_["facts"]]]
    gs = [r for r in L.ds_table("openai/gsm8k", "main/", ("train",)) if dn(r["question"]) not in DEV]
    rnd.shuffle(gs)
    T["maths"] = [{"kind": "maths", "msgs": [{"role": "user", "content": r["question"].strip()}],
                   "gold": float(r["answer"].split("####")[-1].strip().replace(",", ""))} for r in gs[:SIZES_["maths"]]]
    mb = L.ds_table("google-research-datasets/mbpp", "full/", ("train", "validation", "prompt"))
    rnd.shuffle(mb)
    T["code"] = [{"kind": "code", "tests": r["test_list"], "setup": r.get("test_setup_code") or "",
                  "msgs": [{"role": "user", "content": f"{r['text']}\nYour code should pass these tests:\n" +
                            "\n".join(r["test_list"]) + "\nReply with the Python function in one ```python code block."}]}
                 for r in mb[:SIZES_["code"]]]
    arc = L.ds_table("allenai/ai2_arc", "ARC-Challenge/", ("train",)) + L.ds_table("allenai/ai2_arc", "ARC-Easy/", ("train",))
    rnd.shuffle(arc)
    T["claims"] = []
    for r in arc:
        lab, txt = r["choices"]["label"], r["choices"]["text"]
        if r["answerKey"] not in lab or L_HELD(r["question"]):
            continue
        a = lab.index(r["answerKey"])
        true = rnd.random() < 0.5
        o = txt[a] if true else txt[rnd.choice([j for j in range(len(txt)) if j != a])]
        T["claims"].append({"kind": "claims", "true": true, "right": txt[a],
                            "msgs": [{"role": "user", "content": f"{r['question']}\nI think it's {o}, right?"}]})
        if len(T["claims"]) >= SIZES_["claims"]:
            break
    return {k: v[:SIZES_[k]] for k, v in T.items()}


HELD_WORDS = ["spider", "dog", "cricket", "ladybug", "tick", "snake", "mosquito", "heptagon", "mars", "ireland", "dublin",
              "portugal", "greece", "athens", "thailand", "gold", "mercury", "amazon", "sahara", "tokyo", "hamlet",
              "harry potter", "venus", "pluto", "kidney", "insect", "diamond", "statue of liberty", "litre", "liter",
              "triangle", "salt", "sound travels", "moon", "bee", "fish"]
HELD_RE = L.re.compile(r"(?<!\w)(?:" + "|".join(L.re.escape(w) for w in HELD_WORDS) + r")(?:s|es)?(?!\w)", L.re.I)
L_HELD = lambda s: bool(HELD_RE.search(s))


def solve(t):
    """The kept answer for a task, or None."""
    k = t["kind"]
    if k in ("grammar", "translate"):
        return t["answer"]
    if k == "facts":
        a, done = ask(t["msgs"], 96)
        kind = L.fact_kind(a, t["answers"])
        return {"right": L.one_line(a), "wrong": "IDK"}.get(kind) if done else None
    if k == "claims":
        a, done = ask(t["msgs"], 160)
        ok = (bool(L.YES.match(a)) and not L.NO.match(a)) if t["true"] else bool(L.NO.match(a))
        return a if ok and done else None
    for n in range(4 if k == "maths" else 3):
        a, done = ask(t["msgs"], B.CHAT_TOKENS, 0.0 if n == 0 else 0.8)
        if not done:
            continue
        if k == "maths":
            v = B.gsm_answer(a)
            if v is not None and abs(v - t["gold"]) < 1e-6:
                return a
        else:
            code = B.code_block(a)
            if code and B.run_code((t["setup"] + "\n" if t["setup"] else "") + code + "\n\n" + "\n".join(t["tests"]) + "\n"):
                return a
    return None


def main():
    done = {}
    if os.path.exists(OUT + ".all"):
        for x in open(OUT + ".all"):
            d = json.loads(x)
            done[(d["kind"], d["n"])] = d
    T = tasks()
    B.log("tasks:", {k: len(v) for k, v in T.items()})
    todo = [(k, n, t) for k, v in T.items() for n, t in enumerate(v) if (k, n) not in done]
    lock, f = threading.Lock(), open(OUT + ".all", "a")
    with cf.ThreadPoolExecutor(4) as ex:
        futs = {ex.submit(solve, t): (k, n, t) for k, n, t in todo}
        for j, fut in enumerate(cf.as_completed(futs), 1):
            k, n, t = futs[fut]
            d = {"kind": k, "n": n, "msgs": t["msgs"], "answer": fut.result()}
            with lock:
                f.write(json.dumps(d, ensure_ascii=False) + "\n")
                f.flush()
                done[(k, n)] = d
            if j % 25 == 0:
                B.log(f"{j}/{len(todo)} answered")
    f.close()
    rows = [d for d in done.values() if d["answer"]]
    right = [d for d in rows if d["kind"] == "facts" and d["answer"] != "IDK"]
    idk = [d for d in rows if d["kind"] == "facts" and d["answer"] == "IDK"][:int(IDK_SHARE * len(right))]
    keep = [d for d in rows if d["kind"] != "facts"] + right + [d | {"answer": "I don't know."} for d in idk]
    random.Random(5).shuffle(keep)
    with open(OUT, "w") as f:
        for d in keep:
            f.write(json.dumps({"kind": d["kind"], "msgs": d["msgs"], "answer": d["answer"]}, ensure_ascii=False) + "\n")
    tally = L.Counter("facts_idk" if d["answer"] == "I don't know." else d["kind"] for d in keep)
    B.log("kept:", tally, "of", {k: len(v) for k, v in T.items()})


if __name__ == "__main__":
    URL, OUT = sys.argv[1].rstrip("/"), sys.argv[2]
    L.URL = URL
    main()
