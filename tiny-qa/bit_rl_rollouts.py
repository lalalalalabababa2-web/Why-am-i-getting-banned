"""Rollouts for a CPU RL round: the current model answers training prompts a few times each, a checker scores every
answer, and each answer's weight is its score minus the mean score of the model's own answers to that prompt (the
group-relative advantage of GRPO, without the std scaling, as in Dr. GRPO). bit_cpu_sft.py then trains on the weighted answers: a plus weight makes that answer
likelier, a minus weight makes it less likely.

    python3 -I bit_rl_rollouts.py URL OUT.jsonl

URL is llama-server with the model being improved (the shipped Q4, so the answers are its own). Prompts are
bit_cpu_sft_data.py's training-split pools (decontaminated against every check set) with a fresh seed. Scores:
  maths      the final number is right            code     MBPP tests pass
  claims     the yes / no is right                facts    right 1, wrong 0, "I don't know." IDK_REWARD
  grammar    the bench's fix score                translate chrF against the reference
With RL_IDK_CANDIDATE=1, facts groups also get one "I don't know." candidate (off by default: in round 1 the
model missed most training fact questions, the candidate won 227 of 261 groups, and the trained model then abstained
on nearly every fact question, including ones it knew: nq 47 -> 7 of 200).
grammar / translate groups also get the reference answer (score 1).
These extra candidates are weighted against the model's own mean but are not part of it, so a good own answer is not
pushed down just because the reference scores higher.
Two answers first; when both score full marks the group is skipped (nothing to learn), else two more.
An answer cut off by the token limit scores 0. Groups are saved as they finish (OUT.all), so a stopped run carries on.
Env: RL_SEED (23), RL_K (4 answers per group), RL_TEMP (0.9), RL_PAR (8 requests in flight), RL_IDK_REWARD (0.2),
     RL_IDK_CANDIDATE (0),
     RL_SIZES (JSON, per-kind prompt counts).
Each OUT line: {"kind", "msgs", "answer", "w"}.
"""
import concurrent.futures as cf
import json
import os
import random
import sys
import threading

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_cpu_sft_data as D  # noqa: E402  (prompt pools)

L, B = D.L, D.B
E = lambda k, d: os.environ.get("RL_" + k, d)
SEED, K, TEMP = int(E("SEED", "23")), int(E("K", "4")), float(E("TEMP", "0.9"))
PAR, IDK_R = int(E("PAR", "8")), float(E("IDK_REWARD", "0.2"))
IDK_CAND = E("IDK_CANDIDATE", "0") == "1"
SIZES = {"grammar": 160, "translate": 192, "facts": 240, "maths": 280, "code": 100, "claims": 80}
SIZES |= json.loads(E("SIZES", "{}"))
MAXTOK = {"maths": B.CHAT_TOKENS, "code": B.CHAT_TOKENS, "facts": 96, "claims": 160, "grammar": 160, "translate": 96}
URL = ""
IDK = "I don't know."


def sample(msgs, max_tokens):
    body = {"messages": msgs, "temperature": TEMP, "top_k": 0, "top_p": 1.0, "min_p": 0.01, "max_tokens": max_tokens,
            "seed": random.randrange(1 << 30), "chat_template_kwargs": {"enable_thinking": False}}
    req = L.urllib.request.Request(URL + "/v1/chat/completions", json.dumps(body).encode(),
                                   {"Content-Type": "application/json"})
    with L.HTTP.open(req, timeout=7200) as r:
        c = json.load(r)["choices"][0]
    return (c["message"]["content"] or "").strip(), c["finish_reason"] == "stop"


def score(t, a, done):
    k = t["kind"]
    if not done:
        return 0.0
    if k == "maths":
        v = B.gsm_answer(a)
        return float(v is not None and abs(v - t["gold"]) < 1e-6)
    if k == "code":
        code = B.code_block(a)
        return float(bool(code) and B.run_code((t["setup"] + "\n" if t["setup"] else "") + code + "\n\n"
                                               + "\n".join(t["tests"]) + "\n"))
    if k == "claims":
        a = L.answer_part(a)
        return float((bool(L.YES.match(a)) and not L.NO.match(a)) if t["true"] else bool(L.NO.match(a)))
    if k == "facts":
        return {"right": 1.0, "abstain": IDK_R}.get(L.fact_kind(a, t["answers"]), 0.0)
    if k == "grammar":
        x = t["msgs"][0]["content"].split("\n", 1)[1].rsplit("\nReply with only the corrected text.", 1)[0]
        return L.fix_score(L.one_line(a), x, t["answer"])
    return L.chrf(L.one_line(a), [t["answer"]])


def group(t):
    """[{"a", "r", "own"}]: the model's answers with their scores, plus the extra candidate for facts / grammar /
    translate; [] when the first two answers both score full marks."""
    c = []
    for n in range(K):
        if n == 2 and all(x["r"] >= 0.999 for x in c):
            return []
        a, done = sample(t["msgs"], MAXTOK[t["kind"]])
        a = L.answer_part(a)                          # the reply after the (empty) think block the prompt already has
        c.append({"a": a, "r": score(t, a, done), "own": True})
    if t["kind"] == "facts" and IDK_CAND:
        c.append({"a": IDK, "r": IDK_R, "own": False})
    elif t["kind"] in ("grammar", "translate"):
        c.append({"a": t["answer"].strip(), "r": 1.0, "own": False})
    return c


def main():
    done = {}
    if os.path.exists(OUT + ".all"):
        for x in open(OUT + ".all"):
            d = json.loads(x)
            done[(d["kind"], d["n"])] = d
    T = D.tasks(SEED, SIZES)
    B.log("prompts:", {k: len(v) for k, v in T.items()})
    todo = [(k, n, t) for k, v in T.items() for n, t in enumerate(v) if (k, n) not in done]
    random.Random(SEED).shuffle(todo)                 # every kind early on, so a stopped run is still a mix
    lock, f = threading.Lock(), open(OUT + ".all", "a")
    with cf.ThreadPoolExecutor(PAR) as ex:
        futs = {ex.submit(group, t): (k, n, t) for k, n, t in todo}
        for j, fut in enumerate(cf.as_completed(futs), 1):
            k, n, t = futs[fut]
            d = {"kind": k, "n": n, "msgs": t["msgs"], "cands": fut.result()}
            with lock:
                f.write(json.dumps(d, ensure_ascii=False) + "\n")
                f.flush()
                done[(k, n)] = d
            if j % 25 == 0:
                B.log(f"{j}/{len(todo)} groups")
    f.close()
    rows, st = [], {}
    for d in done.values():
        s = st.setdefault(d["kind"], L.Counter())
        s["groups"] += 1
        own = [x["r"] for x in d["cands"] if x["own"]]
        s["skipped"] += not d["cands"]
        s["answers"] += len(own)
        s["mean_x100"] += round(100 * sum(own) / len(own)) if own else 100
        if not d["cands"]:
            continue
        m = sum(own) / len(own)
        for x in d["cands"]:
            if abs(x["r"] - m) >= 0.02 and x["a"]:
                rows.append({"kind": d["kind"], "msgs": d["msgs"], "answer": x["a"], "w": round(x["r"] - m, 4)})
                s["rows+" if x["r"] > m else "rows-"] += 1
    random.Random(SEED + 1).shuffle(rows)
    with open(OUT, "w") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    for k, s in sorted(st.items()):
        B.log(f"{k}: {s['groups']} groups, {s['skipped']} skipped (all right), {s['answers']} answers, "
              f"mean score {s['mean_x100'] / max(1, s['groups']):.0f}%, rows +{s['rows+']} / -{s['rows-']}")
    B.log(f"ROLLOUTS DONE: {len(rows)} weighted rows")


if __name__ == "__main__":
    URL, OUT = sys.argv[1].rstrip("/"), sys.argv[2]
    D.URL = L.URL = URL
    main()
