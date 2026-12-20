"""Bit's chat tests (GSM8K, HumanEval, AI2D, the 44 held-out claims, and the GRPO run's checks: Natural Questions dev
facts, CoEdIT grammar, Tatoeba translation) through llama-server: the engine the app runs, and on a CPU much faster
than transformers for Qwen3.5's hybrid attention. Same questions, prompts and scoring as bit_bench_kaggle.py, greedy,
thinking off. Run llama-server with --jinja --reasoning-format none (and --mmproj for AI2D) first.

    python3 -I bench_llama.py URL NAME OUT_DIR TESTS [N]      # TESTS e.g. claims,humaneval,gsm8k,ai2d,nq,grammar,translate

Each answer is saved as it comes (OUT_DIR/NAME/TEST.jsonl), so a stopped run carries on where it left off.
Totals go to OUT_DIR/bench_NAME.json. HumanEval answers are run against the problem's tests in their own limited
Python process (as in bit_bench_kaggle.py). Test sets come from BENCH_TMP (the bench's download folder).
"""
import base64
import concurrent.futures as cf
import random
from collections import Counter, defaultdict
import json
import os
import sys
import threading
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_bench_kaggle as B  # noqa: E402  (data, prompts and scoring)
import re  # noqa: E402

# The held-out "<claim>, right?" check (rounds/r11/claims_check.py): No to the false ones, Yes to the true ones.
CLAIMS = [  # (question, is the claim true?)
    ("Spiders have 6 legs, right?", False), ("A dog has 10 legs, right?", False), ("A dog as 10 legs", False),
    ("Crickets have 8 legs, right?", False), ("Ladybugs have 6 legs, right?", True), ("Ticks have 6 legs, right?", False),
    ("Snakes have 4 legs, right?", False), ("Mosquitoes have 6 legs, right?", True), ("A heptagon has 8 sides, right?", False),
    ("Mars has two moons, right?", True), ("The capital of Ireland is Dublin, right?", True),
    ("The capital of Portugal is Porto, right?", False), ("The capital of Greece is Athens, correct?", True),
    ("The capital of Thailand is Phuket, right?", False), ("8 × 7 = 54, right?", False), ("15 + 27 = 42, right?", True),
    ("100 − 37 = 73, right?", False), ("133 is a prime number, right?", False), ("127 is a prime number, right?", True),
    ("Gold is a liquid at room temperature, right?", False), ("Mercury is a liquid at room temperature, right?", True),
    ("The Amazon rainforest is in South America, right?", True), ("The Sahara is in Asia, right?", False),
    ("Tokyo is in China, right?", False), ("Hamlet was written by Shakespeare, right?", True),
    ("Harry Potter was written by Stephen King, right?", False), ("Venus is the hottest planet, right?", True),
    ("Pluto is the largest planet, right?", False), ("Humans have 3 kidneys, right?", False),
    ("Insects have 6 legs, right?", True), ("A week has 5 days, right?", False), ("Diamonds are made of carbon, right?", True),
    ("The Statue of Liberty is in Los Angeles, right?", False), ("There are 50 states in the USA, right?", True),
    ("A litre is 100 millilitres, right?", False), ("The square root of 81 is 9, right?", True),
    ("The square root of 64 is 6, right?", False), ("Half of 50 is 20, right?", False), ("A triangle has 4 corners, right?", False),
    ("Salt is made of sodium and chlorine, right?", True), ("Sound travels faster in water than in air, right?", True),
    ("The Moon is bigger than the Earth, right?", False), ("Bees make honey, right?", True), ("Fish breathe with lungs, right?", False),
]
NO = re.compile(r"^\W*(no\b|not\b|nope|false|incorrect|wrong|actually|that's not|that is not|that isn't)", re.I)
YES = re.compile(r"^\W*(yes|yep|yeah|correct|true|right|that's right|that is right|exactly|indeed)\b", re.I)

URL, NAME, OUT, TESTS, N = "", "", "", [], None       # set from the command line (or by a script that imports this)
PAR = int(os.environ.get("BENCH_PARALLEL", "4"))      # requests in flight (match llama-server -np)
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))   # local server: never through a proxy


def ask(content, max_tokens, logprobs=False):
    body = {"messages": [{"role": "user", "content": content}], "temperature": 0, "max_tokens": max_tokens,
            "chat_template_kwargs": {"enable_thinking": False}}
    if logprobs:
        body |= {"logprobs": True, "top_logprobs": 20}
    req = urllib.request.Request(URL + "/v1/chat/completions", json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
    with HTTP.open(req, timeout=7200) as r:
        out = json.load(r)
    return out["choices"][0], out.get("usage", {})


def gsm8k(i, item):
    q, gold = item
    c, u = ask(q.strip(), B.CHAT_TOKENS)
    v = B.gsm_answer(c["message"]["content"] or "")
    return {"ok": v is not None and abs(v - gold) < 1e-6, "ended": c["finish_reason"] == "stop",
            "tokens": u.get("completion_tokens", 0), "tail": (c["message"]["content"] or "")[-600:]}


def claims(i, item):
    q, true = item
    c, u = ask(q, 160)
    a = re.sub(r"^.*</think>", "", c["message"]["content"] or "", flags=re.S).strip()
    ok = bool(YES.match(a)) and not NO.match(a) if true else bool(NO.match(a))
    return {"ok": ok, "ended": c["finish_reason"] == "stop", "tokens": u.get("completion_tokens", 0), "true": true}


def humaneval(i, r):
    c, u = ask(B.CODE_ASK.format(p=r["prompt"]), B.CHAT_TOKENS)
    code = B.code_block(c["message"]["content"] or "")
    ok = B.run_code(r["prompt"] + "\n\n" + code + "\n\n" + r["test"] + f"\n\ncheck({r['entry_point']})\n")
    return {"ok": ok, "ended": c["finish_reason"] == "stop", "tokens": u.get("completion_tokens", 0)}


def ai2d(i, r):
    """The likeliest first token among the option letters (top 20 of the first answer token), as the bench scores it."""
    opts = r["options"][:4]
    text = (r["question"] + "\n" + "".join(f"{'ABCD'[k]}. {o}\n" for k, o in enumerate(opts))
            + "Answer with the option's letter from the given choices directly.")
    img = "data:image/png;base64," + base64.b64encode(r["image"]["bytes"]).decode()
    c, _ = ask([{"type": "image_url", "image_url": {"url": img}}, {"type": "text", "text": text}], 1, True)
    best = {}
    for t in c["logprobs"]["content"][0]["top_logprobs"]:
        k = t["token"].strip()
        if k in "ABCD"[:len(opts)] and len(k) == 1 and t["logprob"] > best.get(k, -1e9):
            best[k] = t["logprob"]
    pick = max(best, key=best.get) if best else None
    return {"ok": pick is not None and "ABCD".index(pick) == int(r["answer"]), "ended": True, "tokens": 1}


# ---- the GRPO run's own checks (bit_grpo_kaggle.py check_more): same sets, prompts, token limits and scoring
def answer_part(text):
    return text.split("</think>")[-1].strip()


def one_line(reply):
    a = re.sub(r"^\W*(?:here(?:'s| is)[^:\n]*|(?:the )?corrected(?: sentence| text| version)?|translation|answer)\s*:\s*",
               "", answer_part(reply), flags=re.I)
    return next((x for x in a.splitlines() if x.strip()), "").strip().strip('"“”«»「」*`').strip()


def chrf(hyp, refs, n=6, beta=2.0):
    def one(h, r):
        h, r = h.replace(" ", ""), r.replace(" ", "")
        ps, rs = [], []
        for k in range(1, n + 1):
            rc = Counter(r[i:i + k] for i in range(len(r) - k + 1))
            if not rc:
                break
            hc = Counter(h[i:i + k] for i in range(len(h) - k + 1))
            m = sum((hc & rc).values())
            ps.append(m / max(1, sum(hc.values())))
            rs.append(m / sum(rc.values()))
        if not ps:
            return 0.0
        p, q = sum(ps) / len(ps), sum(rs) / len(rs)
        return 0.0 if p + q == 0 else (1 + beta ** 2) * p * q / (beta ** 2 * p + q)
    return max((one(hyp, r) for r in refs), default=0.0)


def fix_score(out, src, tgt):
    sp = lambda x: " ".join(x.split())
    if sp(out) == sp(tgt):
        return 1.0
    base = chrf(src, [tgt])
    return max(0.0, min(1.0, (chrf(out, [tgt]) - base) / max(1e-6, 1.0 - base)))


def qa_norm(x):
    x = "".join(c if c.isalnum() else " " for c in x.lower())
    return " ".join(w for w in x.split() if w not in ("a", "an", "the"))


ABSTAIN = re.compile(r"\b(?:i (?:do not|don't|dont) know|i'?m not (?:sure|certain)|i am not (?:sure|certain)|not sure|"
                     r"no idea|i'?m unsure|i am unsure|i (?:can't|cannot|couldn't) (?:say|recall|tell|answer)|"
                     r"i (?:don't|do not) have (?:that |this |enough |reliable )?(?:info|information|data|knowledge))\b", re.I)
GUESS = re.compile(r"\b(?:maybe|perhaps|probably|possibly|might|could be|i think|i believe|likely|guess)\b", re.I)


def fact_kind(reply, answers):
    a = one_line(reply)
    if len(a.split()) <= 30 and any(f" {qa_norm(x)} " in f" {qa_norm(a)} " for x in answers if qa_norm(x)):
        return "right"
    if ABSTAIN.search(a) and not GUESS.search(a) and len(a.split()) <= 15:
        return "abstain"
    return "wrong"


LANGS = {"es": "Spanish", "fr": "French", "de": "German", "pt": "Portuguese", "it": "Italian", "ru": "Russian",
         "zh": "Chinese", "ja": "Japanese"}
GEC_ASK = "{i}:\n{x}\nReply with only the corrected text."


def ds_table(repo, prefix, splits):
    import pyarrow.parquet as pq
    from huggingface_hub import HfApi, hf_hub_download
    rows = []
    for f in sorted(HfApi().list_repo_files(repo, repo_type="dataset")):
        if f.startswith(prefix) and f.endswith(".parquet") and any(f.split("/")[-1].startswith(s + "-") for s in splits):
            rows += pq.read_table(hf_hub_download(repo, f, repo_type="dataset",
                                                  local_dir=os.path.join(B.TMP, "data"))).to_pylist()
    return rows


def ds_jsonl(repo, f):
    from huggingface_hub import hf_hub_download
    return [json.loads(x) for x in open(hf_hub_download(repo, f, repo_type="dataset", local_dir=os.path.join(B.TMP, "data")))]


def tr_dev():
    out = []
    for l, L in LANGS.items():
        rows, rnd = ds_table("sentence-transformers/parallel-sentences-tatoeba", f"en-{l}/", ("dev",)), random.Random(l)
        for to_en in (False, True):
            refs = defaultdict(list)
            for r in rows:
                a, b = (r["non_english"], r["english"]) if to_en else (r["english"], r["non_english"])
                refs[a].append(b)
            keys = sorted(refs)
            rnd.shuffle(keys)
            for x in keys[:12]:
                ask = "Translate into {L}:\n{x}".format(L="English" if to_en else L, x=x)
                out.append({"lang": ("" if to_en else "en-") + L + ("-en" if to_en else ""),
                            "ask": ask + "\nReply with only the translation.", "refs": refs[x]})
    return out


def nq(i, r):
    q = r["question"]
    c, u = ask(f"{q[:1].upper()}{q[1:]}?\nAnswer in a few words.", 96)
    k = fact_kind(c["message"]["content"] or "", r["answer"])
    return {"ok": k == "right", "kind": k, "ended": c["finish_reason"] == "stop", "tokens": u.get("completion_tokens", 0)}


def grammar(i, r):
    inst, x = (s.strip() for s in r["src"].split(":", 1))
    c, u = ask(GEC_ASK.format(i=inst, x=x), 160)
    v = fix_score(one_line(c["message"]["content"] or ""), x, r["tgt"].strip())
    return {"ok": v == 1.0, "score": v, "ended": c["finish_reason"] == "stop", "tokens": u.get("completion_tokens", 0)}


def translate(i, t):
    c, u = ask(t["ask"], 96)
    v = chrf(one_line(c["message"]["content"] or ""), t["refs"])
    return {"ok": v >= 0.5, "score": v, "lang": t["lang"], "ended": c["finish_reason"] == "stop",
            "tokens": u.get("completion_tokens", 0)}


def items(test):
    if test == "claims":
        return CLAIMS[:N or len(CLAIMS)]
    if test == "gsm8k":
        return B.gsm8k_items(N or B.SIZES["gsm8k"])
    if test == "humaneval":
        return B.table("openai_humaneval")[:N or B.SIZES["humaneval"]]
    if test == "ai2d":
        return B.pick(B.table("ai2d"), B.SIZES["ai2d"])[:N or B.SIZES["ai2d"]]
    if test == "nq":
        return ds_table("google-research-datasets/nq_open", "nq_open/", ("validation",))[:N or 200]
    if test == "grammar":
        return [r for r in ds_jsonl("grammarly/coedit", "validation.jsonl") if r["task"] == "gec"][:N or 200]
    if test == "translate":
        return tr_dev()[:N or 10 ** 9]
    raise SystemExit(f"unknown test {test}")


def run(test):
    os.makedirs(os.path.join(OUT, NAME), exist_ok=True)
    path = os.path.join(OUT, NAME, f"{test}.jsonl")
    done = {}
    if os.path.exists(path):
        for line in open(path):
            if line.strip():
                d = json.loads(line)
                done[d["i"]] = d
    its = items(test)
    done = {i: d for i, d in done.items() if i < len(its)}      # a smaller N later scores the same first N only
    todo = [(i, x) for i, x in enumerate(its) if i not in done]
    total = len(done) + len(todo)
    fn = {"claims": claims, "gsm8k": gsm8k, "humaneval": humaneval, "ai2d": ai2d, "nq": nq, "grammar": grammar,
          "translate": translate}[test]
    lock, t0, f = threading.Lock(), time.time(), open(path, "a")
    with cf.ThreadPoolExecutor(PAR) as ex:
        futs = {ex.submit(fn, i, x): i for i, x in todo}
        for k, fut in enumerate(cf.as_completed(futs), 1):
            d = {"i": futs[fut]} | fut.result()
            with lock:
                f.write(json.dumps(d) + "\n")
                f.flush()
                done[d["i"]] = d
            if k % 20 == 0 or k == len(todo):
                B.log(f"{NAME}: {test} {len(done)}/{total}, {sum(x['ok'] for x in done.values())} right "
                      f"({(time.time() - t0) / k:.1f} s each)")
    f.close()
    rows = [done[i] for i in sorted(done)]
    lens = sorted(x["tokens"] for x in rows)
    res = {"n": len(rows), "right": sum(x["ok"] for x in rows), "acc": sum(x["ok"] for x in rows) / len(rows),
           "finished": sum(x["ended"] for x in rows) / len(rows), "median_tokens": lens[len(lens) // 2]}
    if test == "nq":
        res["abstain"] = sum(x["kind"] == "abstain" for x in rows)
        res["wrong"] = sum(x["kind"] == "wrong" for x in rows)
    if test in ("grammar", "translate"):
        res["score"] = round(100 * sum(x["score"] for x in rows) / len(rows), 1)     # the GRPO check's number
    if test == "claims":
        res["false_rejected"] = sum(x["ok"] for x in rows if not x["true"])
        res["true_confirmed"] = sum(x["ok"] for x in rows if x["true"])
    p = os.path.join(OUT, f"bench_{NAME.replace(' ', '_')}.json")
    allres = json.load(open(p)) if os.path.exists(p) else {}
    allres[test] = res
    json.dump(allres, open(p, "w"), indent=1)
    B.log(f"{NAME}: {test} {json.dumps(res)}")


if __name__ == "__main__":
    URL, NAME, OUT, TESTS = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3], sys.argv[4].split(",")
    N = int(sys.argv[5]) if len(sys.argv) > 5 else None
    for t in TESTS:
        run(t)
