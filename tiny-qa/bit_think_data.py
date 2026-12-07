"""Teaching Bit to decide for itself when to think.

With the "auto" chat template (auto_template below), a reply starts right after "<|im_start|>assistant\\n" and the
model writes "<think>...</think>" itself when a question needs working out, or an empty "<think></think>" when it
doesn't. enable_thinking=false still forces the empty block, so the app's thinking switch reads: on = auto, off = never.

    python3 bit_think_data.py template MODEL_DIR OUT_DIR   OUT_DIR: the model's files (linked) with the auto template
    python3 bit_think_data.py make                          the training examples (THINK_OUT, a JSONL file)
    python3 bit_think_data.py make_off                      worked GSM8K answers with thinking off (OFF_MIN chars)
    python3 bit_think_data.py eval                          how often it thinks, and GSM8K accuracy, in auto mode

make: the model solves GSM8K and ARC-Challenge training questions with thinking forced on; the traces that reach the
right answer (and close </think> within THINK_MAX tokens) become "think" examples. Easy questions from Bit's own chat
and code answers (THINK_TEXT, the teacher JSONL) become "easy" examples with an empty think block.

    THINK_MODEL  the model (HF folder)              THINK_OUT    output JSONL (make) or report JSON (eval)
    THINK_TEXT   teacher JSONL for easy examples    THINK_GSM    GSM8K training questions tried (1500)
    THINK_ARC    ARC-Challenge training questions tried (1100)  THINK_EASY  easy examples (as many as think ones)
    THINK_GSM_FROM, THINK_ARC_FROM  skip that many of the (shuffled) questions, e.g. those an earlier run used (0)
    THINK_MAX    longest trace in tokens (1200)     THINK_BATCH  generation batch (48)
    THINK_N      eval: GSM8K test questions and chat questions each (200)
    THINK_EXCLUDE  eval: a training JSONL whose questions are left out of the chat questions
"""
import json
import os
import random
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

FORCED = '''    {%- if enable_thinking -%}
        {{- "<think>" -}}
    {%- else -%}
        {{- "<think></think>" -}}
    {%- endif -%}'''
AUTO = '''    {%- if not enable_thinking -%}
        {{- "<think></think>" -}}
    {%- endif -%}'''
SWITCH = re.compile(r"\{%-? set enable_thinking = (?:false|enable_thinking \| default\((?:true|false)\)) -?%\}")
EASY_KINDS = ("chat_en", "chat_es", "code")


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def auto_chat_template(t):
    """LFM3's chat template (or Bit's, with thinking switched off) -> the auto one."""
    t, n1 = SWITCH.subn("{%- set enable_thinking = enable_thinking | default(true) -%}", t)
    if FORCED not in t or n1 != 1:
        raise RuntimeError("not an LFM3 chat template with one thinking switch")
    return t.replace(FORCED, AUTO)


def template(src, dst):
    os.makedirs(dst, exist_ok=True)
    for f in os.listdir(src):
        if f == "chat_template.jinja" or not os.path.isfile(os.path.join(src, f)):
            continue
        p = os.path.join(dst, f)
        if not os.path.lexists(p):
            os.symlink(os.path.abspath(os.path.join(src, f)), p)
    t = open(os.path.join(src, "chat_template.jinja"), encoding="utf-8").read()
    open(os.path.join(dst, "chat_template.jinja"), "w", encoding="utf-8").write(auto_chat_template(t))
    log(f"auto-thinking chat template -> {dst}")


def table(repo, path):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    return pq.read_table(hf_hub_download(repo, path, repo_type="dataset")).to_pylist()


def letter_of(text):
    m = re.search(r"\b([A-E])\b", text.split("</think>")[-1])
    return m.group(1) if m else None


def forced(m, q):
    """The chat prompt with a thinking block opened (whatever the template does)."""
    p = m.chat([{"role": "user", "content": q}], False)
    if not p.endswith("<think></think>"):
        raise RuntimeError("the chat template does not end in an empty think block when thinking is off")
    return p[:-len("</think>")]


def make():
    import torch
    import bit_bench_kaggle as B
    m = B.Model(os.environ["THINK_MODEL"], torch.device("cuda:0" if torch.cuda.is_available() else "cpu"))
    mx, batch = int(os.environ.get("THINK_MAX", "1200")), int(os.environ.get("THINK_BATCH", "48"))
    gsm = table("openai/gsm8k", "main/train-00000-of-00001.parquet")
    random.Random(0).shuffle(gsm)
    g0, a0 = int(os.environ.get("THINK_GSM_FROM", "0")), int(os.environ.get("THINK_ARC_FROM", "0"))
    gsm = gsm[g0:g0 + int(os.environ.get("THINK_GSM", "1500"))]
    arc = table("allenai/ai2_arc", "ARC-Challenge/train-00000-of-00001.parquet")
    random.Random(0).shuffle(arc)
    arc = arc[a0:a0 + int(os.environ.get("THINK_ARC", "1100"))]
    tasks = []
    for r in gsm:
        tasks.append(("gsm", r["question"].strip(), float(r["answer"].split("####")[-1].strip().replace(",", ""))))
    for r in arc:
        labels, texts = r["choices"]["label"], r["choices"]["text"]
        if r["answerKey"] not in labels:
            continue
        q = (r["question"].strip() + "\n" + "".join(f"{'ABCDE'[i]}. {t}\n" for i, t in enumerate(texts))
             + "Answer with the letter of the right choice, then say why in a sentence.")
        tasks.append(("arc", q, "ABCDE"[labels.index(r["answerKey"])]))
    log(f"{len(tasks)} hard questions; thinking forced on, up to {mx} tokens")
    t = time.time()
    outs = m.generate([forced(m, q) for _, q, _ in tasks], mx, batch=batch)
    log(f"generated in {(time.time() - t) / 60:.1f} min")
    keep, stats = [], {"gsm": [0, 0, 0], "arc": [0, 0, 0]}          # tried, closed, right
    for (kind, q, gold), (a, ended) in zip(tasks, outs):
        st = stats[kind]
        st[0] += 1
        if "</think>" not in a or not ended:
            continue
        st[1] += 1
        trace, answer = a.split("</think>", 1)
        if not trace.strip() or not answer.strip():
            continue
        if kind == "gsm":
            v = B.gsm_answer(a)
            ok = v is not None and abs(v - gold) < 1e-6
        else:
            ok = letter_of(a) == gold
        if ok:
            st[2] += 1
            keep.append({"kind": "think", "src": kind, "q": q, "a": "<think>" + trace.rstrip() + "</think>" + answer})
    for k, (n, c, r) in stats.items():
        log(f"{k}: {n} tried, {c} finished thinking, {r} right and kept")
    easy = [json.loads(l) for l in open(os.environ["THINK_TEXT"], encoding="utf-8")]
    easy = [e for e in easy if e.get("kind") in EASY_KINDS]
    random.Random(1).shuffle(easy)
    easy = easy[:int(os.environ.get("THINK_EASY", len(keep)))]
    rows = keep + [{"kind": "easy", "src": e["kind"], "q": e["q"], "a": "<think></think>" + e["a"]} for e in easy]
    random.Random(2).shuffle(rows)
    out = os.environ["THINK_OUT"]
    with open(out, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    json.dump({k: dict(zip(("tried", "finished", "kept"), v)) for k, v in stats.items()} | {"easy": len(easy)},
              open(out + ".stats.json", "w"), indent=1)
    log(f"{len(keep)} think + {len(easy)} easy examples -> {out}")


def make_off():
    """Worked answers with thinking off: the model answers GSM8K training questions straight away; the right answers
    that show their working (at least OFF_MIN characters) become "off" examples (asked with thinking off)."""
    import torch
    import bit_bench_kaggle as B
    m = B.Model(os.environ["THINK_MODEL"], torch.device("cuda:0" if torch.cuda.is_available() else "cpu"))
    gsm = table("openai/gsm8k", "main/train-00000-of-00001.parquet")
    random.Random(0).shuffle(gsm)
    g0 = int(os.environ.get("THINK_GSM_FROM", "0"))
    gsm = gsm[g0:g0 + int(os.environ.get("THINK_GSM", "2000"))]
    mn = int(os.environ.get("OFF_MIN", "120"))
    outs = m.generate([m.chat([{"role": "user", "content": r["question"].strip()}], False) for r in gsm],
                      int(os.environ.get("THINK_MAX", "512")), batch=int(os.environ.get("THINK_BATCH", "96")))
    keep, right = [], 0
    for r, (a, ended) in zip(gsm, outs):
        gold = float(r["answer"].split("####")[-1].strip().replace(",", ""))
        v = B.gsm_answer(a)
        if v is None or abs(v - gold) > 1e-6 or not ended:
            continue
        right += 1
        a = a.split("</think>")[-1].strip()
        if len(a) >= mn:
            keep.append({"kind": "off", "src": "gsm_own", "q": r["question"].strip(), "a": a, "off": True})
    with open(os.environ["THINK_OUT"], "w", encoding="utf-8") as f:
        for r in keep:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    log(f"thinking off: {right} of {len(gsm)} right, {len(keep)} worked answers kept -> {os.environ['THINK_OUT']}")


def eval_():
    """Auto mode (the template's default): how often it opens a non-empty think block on GSM8K test questions and
    on everyday chat questions it was not trained on, and its GSM8K accuracy; thinking off for comparison."""
    import torch
    import bit_bench_kaggle as B
    m = B.Model(os.environ["THINK_MODEL"], torch.device("cuda:0" if torch.cuda.is_available() else "cpu"))
    n, batch = int(os.environ.get("THINK_N", "200")), int(os.environ.get("THINK_BATCH", "48"))
    gsm = B.gsm8k_items(n)
    easy = [json.loads(l) for l in open(os.environ["THINK_TEXT"], encoding="utf-8")]
    easy = [e["q"] for e in easy if e.get("kind") in EASY_KINDS]
    random.Random(9).shuffle(easy)
    if os.environ.get("THINK_EXCLUDE"):              # questions a training file used
        seen = {json.loads(l)["q"] for l in open(os.environ["THINK_EXCLUDE"], encoding="utf-8")}
        easy = [q for q in easy if q not in seen]
    chat = easy[-n:]                                 # the far end of the shuffle: not among the training examples
    rep = {}

    def thought(a):
        return "</think>" in a and a.split("</think>")[0].replace("<think>", "").strip() != ""

    for name, think in (("auto", True), ("off", False)):
        outs = m.generate([m.chat([{"role": "user", "content": q.strip()}], think) for q, _ in gsm],
                          int(os.environ.get("THINK_MAX", "1200")), batch=batch)
        right = sum(1 for (q, gold), (a, e) in zip(gsm, outs)
                    if (v := B.gsm_answer(a)) is not None and abs(v - gold) < 1e-6 and (not think or "</think>" in a))
        rep[f"gsm8k_{name}"] = {"acc": right / len(gsm), "thinks": sum(thought(a) for a, _ in outs) / len(gsm),
                                "finished": sum(e for _, e in outs) / len(gsm)}
        log(name, rep[f"gsm8k_{name}"])
    outs = m.generate([m.chat([{"role": "user", "content": q}], True) for q in chat], 256, batch=batch)
    rep["chat_auto"] = {"thinks": sum(thought(a) for a, _ in outs) / len(chat),
                        "samples": [{"q": q, "a": a[:300]} for q, (a, _) in list(zip(chat, outs))[:5]]}
    log("chat auto: thinks on", rep["chat_auto"]["thinks"])
    json.dump(rep, open(os.environ["THINK_OUT"], "w"), indent=1, ensure_ascii=False)


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "template":
        template(sys.argv[2], sys.argv[3])
    else:
        {"make": make, "make_off": make_off, "eval": eval_}[cmd]()
