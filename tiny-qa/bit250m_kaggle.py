#!/usr/bin/env python3
"""
Bit 250M on a Kaggle GPU: exactly 250,000,000 parameters, trained start to finish in one session.

  1. pretrain on general English and Spanish text: FineWeb-Edu, FineWeb-2 (Spanish), Wikipedia
  2. instruction-tune on Bit's questions (meanings, translations, maths typed any way, spelling,
     Wikipedia "What is X?"), open chat data (OpenAssistant oasst2 en/es, Dolly 15k, Spanish Alpaca) and
     coding (Magicoder OSS-Instruct, CodeAlpaca, code_instructions_120k); pretraining also reads Python
     source (codeparrot-clean)
  3. grade it on held-out questions and export bit-250m.gguf (llama architecture, Q8_0/Q5_0) for the
     Offline AI app

The whole run is planned from a time budget (BIT_HOURS, default 11) so it ends inside Kaggle's 12-hour
session: it measures its own speed, then decides how much text to read and how many steps to take.
Uses every GPU it finds (2 x T4 on Kaggle, with DDP), fp16 autocast, or bf16 where the GPU has it.

    BIT_SMOKE=1 BIT_HOURS=0.3 python3 bit250m_kaggle.py   # the whole pipeline in minutes on a CPU

Outputs (in BIT_OUT, default /kaggle/working): bit-250m.gguf, bit-250m-fp16.pt, tokenizer.json,
report.json, and the log on stdout.
"""
import gzip
import json
import math
import os
import random
import re
import shutil
import subprocess
import sys
import time

import numpy as np

T0 = time.time()
SMOKE = os.environ.get("BIT_SMOKE") == "1"
HOURS = float(os.environ.get("BIT_HOURS", "11"))
OUT = os.environ.get("BIT_OUT", "/kaggle/working")
TMP = os.environ.get("BIT_TMP", "/tmp/bit250m")
REPO = "https://github.com/lalalalalabababa2-web/why-am-i-getting-banned.git"
BRANCH = "ccr-fa9c30c3-tkm7p7"
SEQ_PRE, SEQ_SFT = (256, 256) if SMOKE else (1024, 1024)
# Per GPU: MICRO rows of SEQ_PRE tokens, ACCUM accumulations per step (an H100 takes e.g. 16 x 2).
MICRO = int(os.environ.get("BIT_MICRO", "2" if SMOKE else "4"))
ACCUM = int(os.environ.get("BIT_ACCUM", "2" if SMOKE else "8"))
# How many source files to download: enough text for a fast GPU to read for hours.
N_WEB_EN = int(os.environ.get("BIT_WEB_EN_FILES", "2"))     # FineWeb-Edu, ~0.7B tokens each
N_WEB_ES = int(os.environ.get("BIT_WEB_ES_FILES", "1"))     # FineWeb-2 Spanish, ~1.5B tokens each
N_CODE = int(os.environ.get("BIT_CODE_FILES", "2"))         # codeparrot-clean, ~0.15B tokens each
N_COSMO = int(os.environ.get("BIT_COSMO_FILES", "1"))       # Cosmopedia v2 textbooks (written by Mixtral), ~0.27B each
# Answers written by a much bigger teacher model (bit_teacher_kaggle.py): a teacher.jsonl path or glob.
TEACHER = os.environ.get("BIT_TEACHER")
TEACHER_REPEAT = int(os.environ.get("BIT_TEACHER_REPEAT", "2"))
N_SFT_CHAT = int(os.environ.get("BIT_SFT_CHAT", "50000"))
N_SFT_CODE = int(os.environ.get("BIT_SFT_CODE", "50000"))
N_SFT_THINK = int(os.environ.get("BIT_SFT_THINK", "40000"))
# Continue from a previous run: the folder holding its bit-250m-fp16.pt and tokenizer.json (on Kaggle, the
# earlier notebook added as an input). BIT_SHARD picks the next slice of the web data so it reads new text.
INIT_DIR = os.environ.get("BIT_INIT_DIR")
INIT_FILE = os.environ.get("BIT_INIT_FILE")                 # e.g. sft.pt; default pretrain.pt, then bit-250m-fp16.pt
# With BIT_SKIP_PRETRAIN=1 and BIT_INIT_DIR holding a pretrain.pt, it goes straight to instruction tuning.
SKIP_PRETRAIN = os.environ.get("BIT_SKIP_PRETRAIN") == "1"
SFT_EPOCHS = float(os.environ.get("BIT_SFT_EPOCHS", "2.5"))
SFT_LR = float(os.environ.get("BIT_SFT_LR", "1.5e-4"))
SHARD = int(os.environ.get("BIT_SHARD", "0"))
RESERVE_MIN = float(os.environ.get("BIT_RESERVE_MIN", "6" if SMOKE else "105"))  # instruction tuning, grading, export
TOK_CHARS = float(os.environ.get("BIT_TOK_CHARS", "4e6" if SMOKE else "3e8"))      # text the tokenizer learns from


def log(*a):
    print(f"[{(time.time() - T0) / 60:7.1f} min]", *a, flush=True)


def left():
    return HOURS * 3600 - (time.time() - T0)


def sh(cmd):
    log("$", cmd)
    subprocess.run(cmd, shell=True, check=True)


def import_bit(qa_dir, size):
    if qa_dir not in sys.path:
        sys.path.insert(0, qa_dir)
    import bit10m as B
    B.use_size(size)
    return B


SIZE = "10m" if SMOKE else "250m"


# ---------------------------------------------------------------------------
# Data
# ---------------------------------------------------------------------------

def hf(repo, path):
    from huggingface_hub import hf_hub_download
    return hf_hub_download(repo, path, repo_type="dataset", local_dir=os.path.join(TMP, "hf"))


def parquet_texts(path, col="text", min_len=200):
    """Texts from a parquet file (column "text"), or from a .json.gz of JSON lines (key "content",
    source code from codeparrot-clean)."""
    if path.endswith(".json.gz"):
        for line in gzip.open(path, "rt", encoding="utf-8"):
            try:
                d = json.loads(line)
            except ValueError:
                continue
            t = d.get("content", "")
            if t and min_len <= len(t) <= 20000 and not d.get("autogenerated"):
                yield t
        return
    import pyarrow.parquet as pq
    for b in pq.ParquetFile(path).iter_batches(batch_size=1000, columns=[col]):
        for t in b.column(0).to_pylist():
            if t and len(t) >= min_len:
                yield t


def corpus_files(src):
    wiki = os.path.join(src, "wiki")
    files = {"wiki_en": [os.path.join(wiki, "20231101.simple", "train-00000-of-00001.parquet")],
             "wiki_es": [os.path.join(wiki, "20231101.es", "train-00000-of-00013.parquet")]}
    if not SMOKE:
        en0, es0, c0 = SHARD * N_WEB_EN, SHARD * N_WEB_ES, 1 + SHARD * N_CODE
        files["web_en"] = [hf("HuggingFaceFW/fineweb-edu", f"sample/10BT/{i:03d}_00000.parquet") for i in range(en0, en0 + N_WEB_EN)]
        files["web_es"] = [hf("HuggingFaceFW/fineweb-2", f"data/spa_Latn/train/000_{i:05d}.parquet") for i in range(es0, es0 + N_WEB_ES)]
        files["code"] = [hf("codeparrot/codeparrot-clean", f"file-{i:012d}.json.gz") for i in range(c0, c0 + N_CODE)]
        if N_COSMO:
            files["cosmo"] = [hf("HuggingFaceTB/smollm-corpus", f"cosmopedia-v2/train-{i:05d}-of-00104.parquet")
                              for i in range(SHARD * N_COSMO, SHARD * N_COSMO + N_COSMO)]
    return files


SHARE = {"web_en": 0.27, "cosmo": 0.25, "web_es": 0.20, "wiki_en": 0.04, "wiki_es": 0.08, "code": 0.12}
# Chat answers that claim to be another assistant (oasst2 says "I am Open Assistant") teach Bit the wrong name.
NOT_BIT = re.compile(r"open ?assistant|laion|chatgpt|openai|language model|modelo de lenguaje|as an ai\b", re.I)


def tokenizer_sample(files, qa_texts, chars):
    """A slice of every source, in proportion, plus Bit's questions, to train the tokenizer on."""
    shares = {k: v for k, v in SHARE.items() if k in files}
    tot = sum(shares.values())
    for name, fs in files.items():
        budget = chars * shares[name] / tot
        n = 0
        for f in fs:
            for t in parquet_texts(f):
                yield t[:4000]
                n += min(len(t), 4000)
                if n >= budget:
                    break
            if n >= budget:
                break
    for t in qa_texts:
        yield t


def tokenize_corpus(tok, files, total_tokens, B):
    """Encodes each source up to its share of total_tokens into a flat uint16 file, documents ended by
    <|end|>. Returns {name: (path, n_tokens)}."""
    shares = {k: v for k, v in SHARE.items() if k in files}
    tot = sum(shares.values())
    out = {}
    for name, fs in files.items():
        cap = int(total_tokens * shares[name] / tot)
        path = os.path.join(TMP, f"{name}.u16")
        n, t0 = 0, time.time()
        with open(path, "wb") as fh:
            batch = []
            for f in fs:
                for t in parquet_texts(f):
                    batch.append(t)
                    if len(batch) == 512:
                        ids = [i for e in tok.encode_batch(batch) for i in e.ids + [B.END_ID]]
                        np.asarray(ids, dtype=np.uint16).tofile(fh)
                        n += len(ids)
                        batch = []
                        if n >= cap:
                            break
                if n >= cap:
                    break
            if batch and n < cap:
                ids = [i for e in tok.encode_batch(batch) for i in e.ids + [B.END_ID]]
                np.asarray(ids, dtype=np.uint16).tofile(fh)
                n += len(ids)
        out[name] = (path, n)
        log(f"tokenized {name}: {n:,} tokens in {time.time() - t0:.0f}s")
    return out


def tokenize_rate(tok, files):
    t = []
    for f in next(iter(files.values())):
        for x in parquet_texts(f):
            t.append(x)
            if len(t) == 2000:
                break
        break
    t0 = time.time()
    n = sum(len(e.ids) for e in tok.encode_batch(t))
    return n / max(1e-6, time.time() - t0)


def chat_data(rng):
    """Single-turn instruction data in English and Spanish."""
    items = []
    # OpenAssistant oasst2: the best-ranked first reply to each English or Spanish prompt.
    p = hf("OpenAssistant/oasst2", "2023-11-05_oasst2_ready.messages.jsonl.gz") if not SMOKE else None
    if p:
        msgs = [json.loads(l) for l in gzip.open(p, "rt", encoding="utf-8")]
        by_id = {m["message_id"]: m for m in msgs}
        best = {}
        for m in msgs:
            par = by_id.get(m.get("parent_id"))
            if m["role"] == "assistant" and par and par.get("parent_id") is None and m.get("lang") in ("en", "es"):
                r = m.get("rank")
                if r is not None and (par["message_id"] not in best or r < best[par["message_id"]][0]):
                    best[par["message_id"]] = (r, par["text"], m["text"], m["lang"])
        for _, q, a, lang in best.values():
            items.append((q, a, f"chat ({lang})"))
    if not SMOKE:
        for l in open(hf("databricks/databricks-dolly-15k", "databricks-dolly-15k.jsonl"), encoding="utf-8"):
            d = json.loads(l)
            q = d["instruction"] + (f"\n\n{d['context']}" if d.get("context") else "")
            items.append((q, d["response"], "chat (en)"))
        import pyarrow.parquet as pq
        t = pq.read_table(hf("bertin-project/alpaca-spanish", "data/train-00000-of-00001-3a8ceb2c27df896f.parquet")).to_pylist()
        for d in t:
            q = d["instruction"] + (f"\n\n{d['input']}" if d.get("input") else "")
            items.append((q, d["output"], "chat (es)"))
    items = [(q.strip(), a.strip(), c) for q, a, c in items if q and a and len(q) < 2000 and len(a) < 2500
             and not NOT_BIT.search(q + a)]
    rng.shuffle(items)
    return items


def teacher_data(rng, test):
    """Answers from the teacher run, minus any question that is in the held-out set."""
    import glob
    paths = sorted(glob.glob(TEACHER, recursive=True)) if TEACHER else []
    held = {re.sub(r"\W+", " ", q.lower()).strip() for q, _, _ in test}
    items = []
    for p in paths:
        for line in open(p, encoding="utf-8"):
            try:
                d = json.loads(line)
            except ValueError:
                continue
            q, a = d.get("q", "").strip(), d.get("a", "").strip()
            if q and a and re.sub(r"\W+", " ", q.lower()).strip() not in held and not NOT_BIT.search(a):
                items.append((q, a, f"teacher {d.get('kind', '')}"))
    rng.shuffle(items)
    return items


# What the Offline AI app sends when web search is on (WebSearch.prompt): the results, this instruction, the message.
WEB_INSTR = ("Using these web results, answer the message below in your own words, the way you would reply without "
             "them: the answer itself first, then the details that matter in a few short sentences or bullet points, "
             "with no headings or labels. If it is just a name or a topic, explain what it is. Do not copy or list the "
             "results; put [1]-style citations after the facts they support. They are from today and newer than your "
             "training: where they differ from what you remember, they are right. Give only links that appear in "
             "them, and if they do not cover it, say so in a few words.")
WEB_DOMAINS = {"en": ["en.wikipedia.org", "britannica.com", "bbc.com", "history.com", "nationalgeographic.com",
                      "reuters.com", "theguardian.com", "nytimes.com", "sciencedaily.com", "simple.wikipedia.org"],
               "es": ["es.wikipedia.org", "elpais.com", "bbc.com", "infobae.com", "elmundo.es", "muyinteresante.es",
                      "nationalgeographic.com.es", "lavanguardia.com"]}
NO_ANSWER = {"en": "The results don't say.", "es": "Los resultados no lo dicen."}
MONTHS = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split()


def _window(text, s, e, width, rng):
    """About `width` characters of text that contain [s, e), cut at spaces, with "…" where it was cut."""
    text = " ".join(text.split())
    if len(text) <= width:
        return text
    lo = max(0, s - rng.randint(0, max(0, width - (e - s))))
    hi = min(len(text), max(e, lo + width))
    if lo > 0:
        sp = text.find(" ", lo, max(lo, s))
        lo = sp + 1 if sp != -1 else lo
    if hi < len(text):
        sp = text.rfind(" ", e, hi)
        hi = sp if sp != -1 else hi
    return ("… " if lo > 0 else "") + text[lo:hi].strip() + (" …" if hi < len(text) else "")


def web_prompt(passages, question, rng):
    date = f"{rng.choice(MONTHS)} {rng.randint(1, 28)}, {rng.randint(2024, 2027)}"
    lines = "\n".join(f"[{i + 1}] {d}: {t}" for i, (d, t) in enumerate(passages))
    return f"Web results (searched today, {date}):\n{lines}\n\n{WEB_INSTR}\n\n{question}"


def rag_data(rng):
    """Answering from web results, in the app's format: SQuAD v2 (English) and SQuAD-es v2 (Spanish) paragraphs as
    the results, with other paragraphs as distractors; the answer cites the result it is in, or says the results
    don't say (unanswerable questions). Returns (train, test) of (prompt, answer, category)."""
    import pyarrow.parquet as pq

    def rows_en(split):
        for d in pq.read_table(hf("rajpurkar/squad_v2", f"squad_v2/{split}-00000-of-00001.parquet")).to_pylist():
            a = d["answers"]
            yield d["title"], d["context"], d["question"], (a["text"][0], a["answer_start"][0]) if a["text"] else None

    def rows_es(split):
        for art in pq.read_table(hf("CarPeAs/squad-es-v2-1-filtrado", f"data/{split}-00000-of-00001.parquet")).to_pylist():
            for par in art["paragraphs"]:
                for qa in par["qas"]:
                    ans = qa.get("answers") or []
                    yield (art["title"], par["context"], qa["question"],
                           None if qa.get("is_impossible") or not ans else (ans[0]["text"], ans[0]["answer_start"]))

    def make(rows, lang, n, cat):
        rows = list(rows)
        rng.shuffle(rows)
        pool = [(t, c) for t, c, _, _ in rows[:5000]]
        out = []
        for title, ctx, q, ans in rows[:n]:
            if ans:
                txt, st = ans
                if ctx[st:st + len(txt)] != txt:
                    continue
                gold = _window(ctx, st, st + len(txt), 600, rng)
                if txt not in gold:
                    continue
            else:
                m = rng.randint(0, max(0, len(ctx) - 1))
                gold = _window(ctx, m, m, 600, rng)
            passages = []
            for _ in range(rng.choice([0, 1, 1, 2])):
                t2, c2 = rng.choice(pool)
                if t2 != title:
                    passages.append((rng.choice(WEB_DOMAINS[lang]), _window(c2, 0, 0, 350, rng)))
            gi = rng.randint(0, len(passages))
            passages.insert(gi, (rng.choice(WEB_DOMAINS[lang]), gold))
            if rng.random() < 0.3:                                    # typed the way people type into search
                q = q.lower().rstrip("?¿ ").lstrip("¿")
            if ans:
                a = ans[0].strip().rstrip(".")
                a = a[:1].upper() + a[1:] + f" [{gi + 1}]."
            else:
                a = NO_ANSWER[lang]
            out.append((web_prompt(passages, q, rng), a, cat))
        return out

    n_en, n_es = (300, 300) if SMOKE else (16000, 10000)
    train = make(rows_en("train"), "en", n_en, "web results (en)") + make(rows_es("train"), "es", n_es, "web results (es)")
    test = (make(rows_en("validation"), "en", 200, "web results (en)")
            + make(rows_es("validation"), "es", 200, "web results (es)"))
    rng.shuffle(train)
    return train, test


def _strip_think(a):
    return re.sub(r"<think>.*?</think>", "", a, flags=re.S).strip()


def followup_data(rng, bit_train, Bm):
    """Questions that only make sense after the one before: (question, answer, category, (previous q, previous a)).
    Real ones from oasst2 (second turns), and Bit's own: capitals ("And Spain?"), sums ("times 3?"), words
    ("And in Spanish?", "Spell it")."""
    out = []
    p = hf("OpenAssistant/oasst2", "2023-11-05_oasst2_ready.messages.jsonl.gz") if not SMOKE else None
    if p:
        msgs = [json.loads(l) for l in gzip.open(p, "rt", encoding="utf-8")]
        kids = {}
        for m in msgs:
            kids.setdefault(m.get("parent_id"), []).append(m)
        best = lambda ms: min((m for m in ms if m["role"] == "assistant" and m.get("rank") is not None),
                              key=lambda m: m["rank"], default=None)
        for root in kids.get(None, []):
            if root.get("lang") not in ("en", "es"):
                continue
            a1 = best(kids.get(root["message_id"], []))
            if not a1:
                continue
            for q2 in kids.get(a1["message_id"], []):
                a2 = best(kids.get(q2["message_id"], []))
                if a2 and len(a2["text"]) < 2500 and not NOT_BIT.search(root["text"] + a1["text"] + q2["text"] + a2["text"]):
                    out.append((q2["text"].strip(), a2["text"].strip(), f"follow-up chat ({root['lang']})",
                                (root["text"], a1["text"])))
                    break
    # Bit's own facts, linked
    def pick(cat, pat):
        rx = re.compile(pat, re.I)
        found = {}
        for q, a, c in bit_train:
            if c == cat:
                m = rx.search(q.strip().rstrip("?.! "))
                if m:
                    found.setdefault(m.group(1).strip().lower(), (q, a, m.group(1).strip()))
        return found
    caps_en = pick("capitals", r"capital (?:city )?of (.+)$")
    caps_es = pick("spanish capitals", r"capital de (.+)$")
    for caps, forms in ((caps_en, ["And {c}?", "and {c}", "What about {c}?", "And for {c}?"]),
                        (caps_es, ["¿Y {c}?", "y {c}", "¿Y la de {c}?", "¿Y de {c}?"])):
        keys = list(caps)
        for k in keys:
            for _ in range(2):
                k2 = rng.choice(keys)
                if k2 != k:
                    q1, a1, _ = caps[k]
                    _, a2, c2 = caps[k2]
                    out.append((rng.choice(forms).format(c=c2), a2, "follow-up capitals", (q1, a1)))
    ops = [("times {k}?", "×", lambda x, k: x * k), ("plus {k}?", "+", lambda x, k: x + k),
           ("minus {k}?", "-", lambda x, k: x - k), ("and times {k}", "×", lambda x, k: x * k),
           ("¿y por {k}?", "×", lambda x, k: x * k), ("¿más {k}?", "+", lambda x, k: x + k),
           ("now add {k}", "+", lambda x, k: x + k), ("double it", None, lambda x, k: x * 2)]
    for _ in range(300 if SMOKE else 6000):
        a, b = rng.randint(1, 60), rng.randint(1, 60)
        f, _, fn = rng.choice(ops)
        k = rng.randint(2, 12)
        q1 = rng.choice(["{a}+{b}", "{a} + {b}", "What is {a}+{b}?", "{a} más {b}"]).format(a=a, b=b)
        out.append((f.format(k=k), str(fn(a + b, k)), "follow-up maths", (q1, str(a + b))))
    def tmpl_rx(ts):
        return re.compile("^(?:" + "|".join(re.escape(t.rstrip("?.!")).replace(re.escape("{w}"), "(?P<w%d>.+)" % i)
                                            for i, t in enumerate(ts)) + ")$", re.I)
    def words(ts, cat):
        rx, got = tmpl_rx(ts), {}
        for q, a, c in bit_train:
            if c == cat:
                m = rx.match(q.strip().rstrip("?.! "))
                if m:
                    w = next(v for v in m.groupdict().values() if v)
                    got.setdefault(w.lower(), (q, a))
        return got
    defs, en2es = words(Bm.EN_DEF, "meaning (en)"), words(Bm.EN2ES, "english to spanish")
    both = [w for w in defs if w in en2es and w.isalpha()]
    rng.shuffle(both)
    for w in both[: (200 if SMOKE else 6000)]:
        r = rng.random()
        if r < 0.4:
            out.append((rng.choice(["And in Spanish?", "How do you say it in Spanish?", "in spanish?", "What is it in Spanish?"]),
                        en2es[w][1], "follow-up words", defs[w]))
        elif r < 0.7:
            out.append((rng.choice(["Spell it", "How do you spell that?", "spell it please", "And how is it spelled?"]),
                        "-".join(w), "follow-up words", defs[w]))
        else:
            out.append((rng.choice(["What does it mean?", "And what does it mean?", "what does that mean"]),
                        defs[w][1], "follow-up words", en2es[w]))
    rng.shuffle(out)
    return out


def code_data(rng):
    """Coding questions with answers: Magicoder OSS-Instruct (many languages), CodeAlpaca, code_instructions_120k."""
    items = []
    if SMOKE:
        return items
    for l in open(hf("ise-uiuc/Magicoder-OSS-Instruct-75K", "data-oss_instruct-decontaminated.jsonl"), encoding="utf-8"):
        d = json.loads(l)
        items.append((d.get("problem", ""), d.get("solution", ""), "code"))
    for path in (hf("sahil2801/CodeAlpaca-20k", "code_alpaca_20k.json"),
                 hf("TokenBender/code_instructions_122k_alpaca_style", "code_instructions_120k.json")):
        for d in json.load(open(path, encoding="utf-8")):
            q = d.get("instruction", "") + (f"\n\n{d['input']}" if d.get("input") else "")
            items.append((q, d.get("output", ""), "code"))
    items = [(q.strip(), a.strip(), c) for q, a, c in items if q and a and len(q) < 3000 and len(a) < 4000]
    rng.shuffle(items)
    return items


def think_data(rng):
    """Answers that think first, in <think>...</think>: GSM8K and MetaMathQA worked solutions, and Bit's sums
    broken into steps when asked for steps. Returns (train, test); test is GSM8K's own test set."""
    import re
    tr, te = [], []
    if not SMOKE:
        import pyarrow.parquet as pq
        for split, out in (("train", tr), ("test", te)):
            for d in pq.read_table(hf("openai/gsm8k", f"main/{split}-00000-of-00001.parquet")).to_pylist():
                steps, _, final = d["answer"].rpartition("####")
                steps = re.sub(r"<<[^>]*>>", "", steps).strip()
                out.append((d["question"].strip(), f"<think>{steps}</think>{final.strip().replace(',', '')}", "gsm8k (thinking)"))
        mm = json.load(open(hf("meta-math/MetaMathQA", "MetaMathQA-395K.json"), encoding="utf-8"))
        rng.shuffle(mm)
        for d in mm:
            steps, sep, final = d.get("response", "").rpartition("The answer is:")
            final = final.strip()
            if sep and final and len(final) <= 40:
                tr.append((d["query"].strip(), f"<think>{steps.strip()}</think>{final}", "maths (thinking)"))
            if len(tr) >= 45000:
                break
    forms = ["Work out {a}{op}{b} step by step.", "Calculate {a}{op}{b} and show your steps.", "Show the steps: {a}{op}{b}",
             "¿Cuánto es {a}{op}{b}? Explica los pasos."]
    for _ in range(300 if SMOKE else 6000):
        op = rng.choice("+-×")
        if op == "+":
            a, b = rng.randint(11, 99), rng.randint(11, 99)
            t, o = a // 10 * 10 + b // 10 * 10, a % 10 + b % 10
            th, ans = f"{a} + {b}: {a // 10 * 10} + {b // 10 * 10} = {t}, {a % 10} + {b % 10} = {o}, {t} + {o} = {a + b}.", a + b
        elif op == "-":
            a = rng.randint(20, 99)
            b = rng.randint(11, a)
            x = a - b // 10 * 10
            th, ans = f"{a} - {b}: {a} - {b // 10 * 10} = {x}, {x} - {b % 10} = {a - b}.", a - b
        else:
            a, b = rng.randint(11, 99), rng.randint(2, 9)
            p1, p2 = a // 10 * 10 * b, a % 10 * b
            th, ans = f"{a} × {b}: {a // 10 * 10} × {b} = {p1}, {a % 10} × {b} = {p2}, {p1} + {p2} = {a * b}.", a * b
        tr.append((rng.choice(forms).format(a=a, op=op, b=b), f"<think>{th}</think>{ans}", "sums (thinking)"))
    rng.shuffle(tr)
    return tr, te


def bit_questions(B, src, rng):
    """Bit's question set (same builder as Bit 10M/100M), sums typed any way, Wikipedia "What is X?"."""
    train, test, _ = B.build(src, seed=0)
    extra = B.maths_formats(rng)
    import nltk
    from wordfreq import top_n_list
    nltk.data.path.insert(0, os.path.join(src, "nltk"))
    from nltk.corpus import wordnet as wn
    skip_en = {w for w in top_n_list("en", 60000)[:40000] if wn.synsets(w)}
    es = json.load(open(os.path.join(src, "es_dict.json"), encoding="utf-8"))
    skip_es = {w for w, v in es.items() if v["gloss"]}
    n_en, n_es = (500, 500) if SMOKE else (30000, 25000)
    w_en, _ = B.wiki_items(os.path.join(src, "wiki", "20231101.simple", "train-00000-of-00001.parquet"), "en",
                           n_en, 0, skip_en, rng)
    w_es, _ = B.wiki_items(os.path.join(src, "wiki", "20231101.es", "train-00000-of-00013.parquet"), "es",
                           n_es, 0, skip_es, rng)
    for q, a, c, g, sp in extra + w_en + w_es:
        (test if sp == "test" else train).append((q, a, c))
    return train, test


# ---------------------------------------------------------------------------
# Training (one process per GPU)
# ---------------------------------------------------------------------------

def amp_dtype(torch):
    if torch.cuda.is_available() and torch.cuda.get_device_capability(0)[0] >= 8:
        return torch.bfloat16
    return torch.float16 if torch.cuda.is_available() else torch.bfloat16


def worker(rank, world, cfg):
    import torch
    import torch.nn.functional as F
    B = import_bit(cfg["qa_dir"], SIZE)
    cuda = torch.cuda.is_available()
    if world > 1:
        import torch.distributed as dist
        os.environ.setdefault("MASTER_ADDR", "127.0.0.1")
        os.environ.setdefault("MASTER_PORT", str(cfg["port"]))
        dist.init_process_group("nccl", rank=rank, world_size=world)
    dev = torch.device(f"cuda:{rank}" if cuda else "cpu")
    if cuda:
        torch.cuda.set_device(dev)
        torch.backends.cuda.matmul.allow_tf32 = True
    torch.manual_seed(1234)
    model = B.Bit10M()
    if cfg.get("init"):
        model.load_state_dict(torch.load(cfg["init"], map_location="cpu", weights_only=False)["model"])
    model.to(dev)
    net = model
    if world > 1:
        from torch.nn.parallel import DistributedDataParallel as DDP
        net = DDP(model, device_ids=[rank])
    decay = [p for p in model.parameters() if p.dim() >= 2]
    rest = [p for p in model.parameters() if p.dim() < 2]
    opt = torch.optim.AdamW([{"params": decay, "weight_decay": 0.1}, {"params": rest, "weight_decay": 0.0}],
                            lr=cfg["lr"], betas=(0.9, 0.95), **({"fused": True} if cuda else {}))
    dtype = amp_dtype(torch)
    scaler = torch.amp.GradScaler("cuda", enabled=cuda and dtype == torch.float16)
    rng = np.random.default_rng(1000 + rank)
    mode, steps, warm = cfg["mode"], cfg["steps"], cfg["warm"]
    MICRO, ACCUM = cfg["micro"], cfg["accum"]

    if mode == "pretrain":
        srcs = [(np.memmap(p, dtype=np.uint16, mode="r"), w) for p, w in cfg["data"]]
        ws = np.array([w for _, w in srcs], dtype=np.float64)
        ws /= ws.sum()
        T = SEQ_PRE

        def batch():
            rows = []
            for _ in range(MICRO):
                arr = srcs[rng.choice(len(srcs), p=ws)][0]
                s = int(rng.integers(0, len(arr) - T - 1))
                rows.append(np.asarray(arr[s:s + T + 1], dtype=np.int64))
            x = torch.from_numpy(np.stack(rows))
            pos = torch.arange(T).expand(MICRO, T)
            return x[:, :-1].to(dev), x[:, 1:].to(dev), pos.to(dev), None
    else:
        d = np.load(cfg["data"])
        idx_all, tgt_all, pos_all, seg_all = d["idx"], d["tgt"], d["pos"], d["seg"]
        order = rng.permutation(len(idx_all))
        cursor = [0]

        def batch():
            if cursor[0] + MICRO > len(order):
                order[:] = rng.permutation(len(idx_all))
                cursor[0] = 0
            sel = order[cursor[0]:cursor[0] + MICRO]
            cursor[0] += MICRO
            seg = torch.from_numpy(seg_all[sel])
            B.SEQ = SEQ_SFT
            mask = B.batch_mask(seg).to(dev)
            return (torch.from_numpy(idx_all[sel]).to(dev), torch.from_numpy(tgt_all[sel]).to(dev),
                    torch.from_numpy(pos_all[sel]).to(dev), mask)

    def lr_at(s):
        if s < warm:
            return cfg["lr"] * (s + 1) / warm
        return cfg["lr"] * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * min(1.0, (s - warm) / max(1, steps - warm)))))

    t0, run, last_save = time.time(), None, time.time()
    for step in range(steps):
        for g in opt.param_groups:
            g["lr"] = lr_at(step)
        for micro in range(ACCUM):
            x, y, pos, mask = batch()
            sync = world > 1 and micro < ACCUM - 1
            ctx = net.no_sync() if sync else _null()
            with ctx:
                with torch.autocast(dev.type, dtype=dtype):
                    h = net(x, pos, mask=mask, return_hidden=True)
                    sel = y != -100                     # score only graded tokens: answers in tuning, all in reading
                    logits = h[sel] @ model.emb.weight.T
                loss = F.cross_entropy(logits.float(), y[sel]) / ACCUM
                scaler.scale(loss).backward()
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        lv = loss.item() * ACCUM
        run = lv if run is None else 0.98 * run + 0.02 * lv
        if rank == 0 and ((step + 1) % cfg["log_every"] == 0 or step + 1 == steps):
            el = time.time() - t0
            tok = (step + 1) * MICRO * ACCUM * world * (SEQ_PRE if mode == "pretrain" else SEQ_SFT)
            log(f"{mode} step {step + 1:,}/{steps:,}  loss {run:.3f}  lr {lr_at(step):.2e}  "
                f"{tok / el:,.0f} tokens/s  {el / 60:.0f} min")
        if rank == 0 and (time.time() - last_save > cfg["save_every_s"] or step + 1 == steps):
            torch.save({"model": model.state_dict(), "step": step + 1}, cfg["out"] + ".tmp")
            os.replace(cfg["out"] + ".tmp", cfg["out"])
            last_save = time.time()
    if world > 1:
        import torch.distributed as dist
        dist.barrier()
        dist.destroy_process_group()


class _null:
    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


def run_workers(cfg):
    import torch
    import torch.multiprocessing as mp
    world = max(1, torch.cuda.device_count())
    cfg["port"] = 29500 + random.randint(0, 999)
    if world > 1:
        mp.spawn(worker, args=(world, cfg), nprocs=world, join=True)
    else:
        worker(0, 1, cfg)


def measure_speed(qa_dir):
    """Seconds per step of the pretraining setup on one GPU, with random tokens. If the GPU runs out of
    memory, halves the micro-batch and doubles accumulation (same tokens per step) until it fits."""
    import torch
    micro, accum = MICRO, ACCUM
    while True:
        try:
            s, mem = _measure(qa_dir, micro, accum)
            return s, mem, micro, accum
        except torch.cuda.OutOfMemoryError:
            torch.cuda.empty_cache()
            if micro == 1:
                raise
            micro, accum = micro // 2, accum * 2
            log(f"out of GPU memory; trying micro-batch {micro} x {accum} accumulations")


def _measure(qa_dir, MICRO, ACCUM):
    import torch
    import torch.nn.functional as F
    B = import_bit(qa_dir, SIZE)
    cuda = torch.cuda.is_available()
    dev = torch.device("cuda:0" if cuda else "cpu")
    model = B.Bit10M().to(dev)
    opt = torch.optim.AdamW(model.parameters(), lr=1e-4, **({"fused": True} if cuda else {}))
    dtype = amp_dtype(torch)
    scaler = torch.amp.GradScaler("cuda", enabled=cuda and dtype == torch.float16)
    x = torch.randint(0, B.V, (MICRO, SEQ_PRE + 1), device=dev)
    pos = torch.arange(SEQ_PRE, device=dev).expand(MICRO, SEQ_PRE)
    times = []
    for i in range(6):
        if cuda:
            torch.cuda.synchronize()
        t = time.time()
        for _ in range(ACCUM):
            with torch.autocast(dev.type, dtype=dtype):
                loss = F.cross_entropy(model(x[:, :-1], pos).float().view(-1, B.V), x[:, 1:].reshape(-1))
            scaler.scale(loss / ACCUM).backward()
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        if cuda:
            torch.cuda.synchronize()
        times.append(time.time() - t)
    step_s = float(np.median(times[2:]))
    mem = torch.cuda.max_memory_allocated() / 1e9 if cuda else 0
    del model, opt
    if cuda:
        torch.cuda.empty_cache()
    return step_s, mem


# ---------------------------------------------------------------------------
# Grading and export
# ---------------------------------------------------------------------------

def loops(text):
    """True when an answer repeats itself: a sentence or line said 3 times, a run of 8 words said 3 times, or a run
    of 4 words said 5 times."""
    parts = [re.sub(r"\W+", " ", p.lower()).strip() for p in re.split(r"[.!?\n]+", text)]
    parts = [p for p in parts if len(p) >= 15]
    if any(parts.count(p) >= 3 for p in set(parts)):
        return True
    w = re.sub(r"[^\w\s]+", " ", text.lower()).split()
    for n, times in ((8, 3), (4, 5)):
        seen = {}
        for i in range(len(w) - n + 1):
            g = tuple(w[i:i + n])
            seen[g] = seen.get(g, 0) + 1
            if seen[g] >= times:
                return True
    return False


def generate(B, model, tok, q, max_new, rng=None, temp=0.7, top_p=0.95, min_p=0.05):
    """Like bit10m.answer, but samples the way the app does when rng is given. Returns (text, ended)."""
    import torch
    ids = [B.Q_ID] + tok.encode(q.strip()).ids + [B.A_ID]
    dev = next(model.parameters()).device
    cache = [{} for _ in range(B.L)]
    with torch.no_grad():
        logits = model(torch.tensor([ids], device=dev), torch.arange(len(ids), device=dev)[None], cache=cache)[0, -1]
        out = []
        for t in range(max_new):
            if rng is None:
                i = int(logits.argmax())
            else:
                p = (logits.float() / temp).softmax(-1)
                p[p < min_p * p.max()] = 0
                sp, si = p.sort(descending=True)
                keep = sp.cumsum(0) - sp < top_p
                sp, si = sp[keep], si[keep]
                i = int(si[int(torch.multinomial(sp / sp.sum(), 1, generator=rng))])
            if i == B.END_ID:
                return tok.decode(out), True
            out.append(i)
            logits = model(torch.tensor([[i]], device=dev), torch.tensor([[len(ids) + t]], device=dev), cache=cache)[0, -1]
    return tok.decode(out), False


# Open questions for the loop test: answers that never end, or say the same thing over and over.
LOOP_QS = ["What is love?", "Whats luck", "What is a volcano?", "Tell me about the Moon.", "Who was Napoleon?",
           "Give me three tips to sleep better.", "Explain how a car engine works.", "Why is the sky blue?",
           "Write a short story about a cat.", "What is the internet?", "How do I make pancakes?", "What is a for loop?",
           "Write a C++ program that prints the numbers 1 to 10.", "What is democracy?", "Tell me about dinosaurs.",
           "What should I do if I'm bored?", "Explain gravity.", "What is money?", "Describe the ocean.",
           "What is artificial intelligence?", "¿Qué es el amor?", "Háblame de la Luna.", "¿Por qué el cielo es azul?",
           "Escribe un cuento corto sobre un perro.", "¿Qué es un volcán?", "Dame tres consejos para estudiar.",
           "¿Quién fue Cristóbal Colón?", "¿Cómo funciona internet?", "Explica la fotosíntesis.", "¿Qué es la democracia?",
           "When gta 6 release", "What porn", "Hi", "Hola", "Who made you?", "What can you do?", "Write a poem about rain.",
           "What is the meaning of life?", "How do planes fly?", "What is Python?"]


GENERAL = ["What is love?", "20+20", "20×20", "What is 15*3?", "100/4", "¿Cuánto es 9×8?",
           "What does dog mean?", "¿Qué significa perro?", "How do you say house in Spanish?",
           "¿Cómo se dice libro en inglés?", "What is the capital of Japan?", "Who was Albert Einstein?",
           "What is photosynthesis?", "Explain gravity in one sentence.", "Write a haiku about the sea.",
           "¿Qué es la fotosíntesis?", "Háblame de Madrid.", "¿Quién fue Cristóbal Colón?",
           "Give me three tips to sleep better.", "What does blorptax mean?", "Who made you?", "How many parameters do you have?",
           "Write a Python function that reverses a string.", "Write a C++ program that prints the numbers 1 to 10.",
           "What does a for loop do?", "Fix this Python code: def add(a, b) return a + b",
           "Escribe una función en Python que sume dos números.", "Write a JavaScript function that checks if a number is even.",
           "Tom has 3 apples and buys 5 more. Then he eats 2. How many apples does he have?", "Work out 47+28 step by step.",
           "A shop sells pens for 4 dollars each. How much do 7 pens cost?"]


def final(ans):
    """The answer without its thinking."""
    import re
    return re.sub(r"<think>.*?</think>", "", ans, flags=re.S).strip()


def grade(qa_dir, ckpt, tok_path, test, per_topic):
    import torch
    B = import_bit(qa_dir, SIZE)
    from tokenizers import Tokenizer
    tok = Tokenizer.from_file(tok_path)
    dev = torch.device("cuda:0" if torch.cuda.is_available() else "cpu")
    model = B.Bit10M()
    model.load_state_dict(torch.load(ckpt, map_location="cpu", weights_only=False)["model"])
    model.to(dev).eval()
    rng = random.Random(5)
    by = {}
    for q, a, c in test:
        by.setdefault(c, []).append((q, a))
    report = {}
    for c, rows in sorted(by.items()):
        rows = rows if len(rows) <= per_topic else rng.sample(rows, per_topic)
        if "thinking" in c:
            rows = rows if len(rows) <= 40 else rng.sample(rows, 40)
        right = sum(final(B.answer(model, tok, q, max_new=400 if "thinking" in c else 96)[0]) == final(a)
                    for q, a in rows)
        report[c] = [right, len(rows)]
    samples = {q: B.answer(model, tok, q, max_new=400)[0] for q in GENERAL}
    # Loop test: greedy, and sampled like the app (temperature 0.7, top-p 0.95, min-p 0.05, no repeat penalty).
    import torch
    g = torch.Generator(device=dev).manual_seed(0)
    looped = {"greedy": [], "sampled": []}
    for q in LOOP_QS:
        for kind, r in (("greedy", None), ("sampled", g)):
            text, ended = generate(B, model, tok, q, 300, rng=r)
            if not ended or loops(text):
                looped[kind].append(q)
    log(f"loop test: {len(looped['greedy'])}/{len(LOOP_QS)} greedy and {len(looped['sampled'])}/{len(LOOP_QS)} "
        f"sampled answers repeat or never end: {looped['sampled'][:8]}")
    tot = [sum(v[0] for v in report.values()), sum(v[1] for v in report.values())]
    log(f"held-out: {tot[0]}/{tot[1]} = {100 * tot[0] / max(1, tot[1]):.1f}% exact")
    for c, (r, n) in sorted(report.items(), key=lambda kv: -kv[1][0] / kv[1][1]):
        log(f"  {c:<26}{r:>4}/{n:<4}")
    for q, a in samples.items():
        log(f"  Q: {q}\n             A: {a}")
    return {"held_out": report, "total": tot, "samples": samples, "loops": looped}


def main():
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    qa_dir = os.environ.get("BIT_QA_DIR")
    if not qa_dir:
        repo = os.path.join(TMP, "repo")
        if not os.path.isdir(repo):
            sh(f"git clone -q --depth 1 -b {BRANCH} {REPO} {repo}")
        qa_dir = os.path.join(repo, "tiny-qa")
        sh(f"{sys.executable} -m pip install -q wordfreq nltk gguf tokenizers pyarrow huggingface_hub requests")
    import torch
    B = import_bit(qa_dir, SIZE)
    log(f"Bit {SIZE}: {sum(p.numel() for p in B.Bit10M().parameters()):,} parameters; "
        f"{torch.cuda.device_count()} GPU(s); "
        f"budget {HOURS} h")

    src = os.environ.get("BIT_SRC") or os.path.join(TMP, "src")
    sh(f"{sys.executable} {qa_dir}/bit10m_sources.py --src {src} --wiki")
    rng = random.Random(0)
    bit_train, bit_test = bit_questions(B, src, rng)
    chat = chat_data(rng)
    code = code_data(rng)
    think, think_test = think_data(rng)
    bit_test += think_test
    teacher = teacher_data(rng, bit_test)
    rag, rag_test = rag_data(rng)
    bit_test += rag_test
    follow = followup_data(rng, bit_train, B)
    log(f"answers from web results: {len(rag):,} ({len(rag_test):,} held out); follow-up questions: {len(follow):,}")
    if teacher:
        log(f"teacher answers: {len(teacher):,} (each seen {TEACHER_REPEAT}x per epoch)")
    log(f"Bit questions: {len(bit_train):,} train, {len(bit_test):,} held out; chat: {len(chat):,}; code: {len(code):,}; "
        f"thinking: {len(think):,}")
    files = {} if SKIP_PRETRAIN else corpus_files(src)

    # Tokenizer: 33,113 tokens (250M), every digit its own token, <|q|> <|a|> <|end|> = 0, 1, 2.
    qa_texts = ([q + "\n" + a for q, a, _ in bit_train[:200000]] + [q + "\n" + a for q, a, _ in chat[:40000]]
                + [q + "\n" + a for q, a, _ in code[:30000]])
    init_ckpt = None
    if INIT_DIR:
        # Continue: the same tokenizer, and the weights the last run ended with (fp16 there, fp32 here).
        from tokenizers import Tokenizer
        tok = Tokenizer.from_file(os.path.join(INIT_DIR, "tokenizer.json"))
        src_ckpt = os.path.join(INIT_DIR, INIT_FILE or "pretrain.pt")
        if not os.path.exists(src_ckpt):
            src_ckpt = os.path.join(INIT_DIR, f"bit-{SIZE}-fp16.pt")
        sd = torch.load(src_ckpt, map_location="cpu", weights_only=False)["model"]
        init_ckpt = os.path.join(TMP, "init.pt")
        torch.save({"model": {k: v.float() for k, v in sd.items()}}, init_ckpt)
        log(f"continuing from {src_ckpt}")
    else:
        tok = B.train_tokenizer(tokenizer_sample(files, qa_texts, TOK_CHARS))
    tok_path = os.path.join(OUT, "tokenizer.json")
    tok.save(tok_path)
    log(f"tokenizer: {tok.get_vocab_size():,} tokens")

    # Plan: how fast it trains (measured in a child process, so this one never holds GPU memory) and how fast
    # it tokenizes decide how much text it reads.
    step_s, mem, micro, accum = measure_in_child(qa_dir)
    world = max(1, torch.cuda.device_count())
    per_step = micro * accum * SEQ_PRE * world
    tps = per_step / step_s * (0.9 if world > 1 else 1.0)
    log(f"speed: {step_s:.2f} s/step on one GPU ({mem:.1f} GB), ~{tps:,.0f} tokens/s on {world}")
    if SKIP_PRETRAIN:
        pre_ckpt = init_ckpt
        log("skipping pretraining: starting from the given weights")
    else:
        rate = tokenize_rate(tok, files)
        avail = left() - RESERVE_MIN * 60
        pre_s = avail / (1 + tps / rate)
        total_tokens = int(tps * pre_s * 1.05)
        log(f"tokenizer {rate:,.0f} tokens/s; plan: read {total_tokens / 1e6:,.0f}M tokens over {pre_s / 3600:.1f} h")
        data = tokenize_corpus(tok, files, total_tokens, B)

        # 1. Pretraining.
        pre_steps = max(20, int((left() - RESERVE_MIN * 60) * tps / per_step))
        pre_ckpt = os.path.join(OUT, "pretrain.pt")
        run_workers({"mode": "pretrain", "qa_dir": qa_dir, "data": [(p, n) for p, n in data.values() if n > SEQ_PRE * 4],
                     "steps": pre_steps, "warm": min(300, pre_steps // 10 + 1), "lr": 3e-4 if init_ckpt else 6e-4,
                     "init": init_ckpt,
                     "out": pre_ckpt, "save_every_s": 1800, "log_every": 5 if SMOKE else 100,
                     "micro": micro, "accum": accum})
        log("pretraining done")

    # 2. Instruction tuning on Bit's questions and chat data, each answer graded, each example on its own.
    # Each example is what the app's chat template sends: the question, often after the exchange before it. A
    # third of the plain questions get an unrelated earlier exchange, so Bit learns to use it only when it matters.
    def prompt_ids(q, prev):
        x = []
        for kind, text in B.chat_prompt(q, prev):
            ids = tok.encode(text).ids
            x += [B.Q_ID] + ids if kind == "q" else [B.A_ID] + ids + [B.END_ID]
        return x + [B.A_ID]

    hist = [(q, _strip_think(a)) for q, a, _ in teacher + bit_train[:60000] + chat[:20000] + think[:3000]
            if len(q) < 300 and 0 < len(_strip_think(a)) < 400]
    plain = (bit_train + chat[: (3000 if SMOKE else N_SFT_CHAT)] + code[: (3000 if SMOKE else N_SFT_CODE)]
             + think[: (300 if SMOKE else N_SFT_THINK)] + teacher * TEACHER_REPEAT + rag
             + [t for t in bit_train if t[2] == "small talk"] * (4 if teacher else 0))
    hrng = random.Random(3)
    ex, n_loop = [], 0
    for q, a, c, prev in [(q, a, c, None) for q, a, c in plain] + follow:
        if prev is None and hist and hrng.random() < (0.15 if c.startswith("web") else 0.33):
            prev = hrng.choice(hist)
        if loops(a):                            # an answer that repeats itself teaches repeating
            n_loop += 1
            continue
        x, ai = prompt_ids(q, prev), tok.encode(a).ids
        if len(x) > 900 or len(ai) > 512:       # skip rather than cut: a cut answer teaches stopping mid-code
            continue
        y = ai + [B.END_ID]
        if len(x) + len(y) <= SEQ_SFT:
            ex.append((x, y))
    B.SEQ = SEQ_SFT
    idx, tgt, pos, seg = B.pack(ex, random.Random(1))
    sft_npz = os.path.join(TMP, "sft.npz")
    np.savez(sft_npz, idx=idx, tgt=tgt, pos=pos, seg=seg)
    sft_tokens = sum(len(x) + len(y) for x, y in ex)
    sft_budget_s = max(60.0, left() - (2 if SMOKE else 30) * 60)
    # Half the rows per micro-batch, twice the accumulation: same rows per step, less GPU memory (the attention
    # mask that keeps packed examples apart costs memory the reading stage does not need).
    sft_micro, sft_accum = max(1, micro // 2), accum * (2 if micro > 1 else 1)
    sft_steps = int(min(sft_budget_s / (step_s * 1.3), SFT_EPOCHS * len(idx) / (sft_micro * world * sft_accum)))
    log(f"dropped {n_loop:,} answers that repeat themselves")
    log(f"instruction tuning: {len(ex):,} examples, {sft_tokens / 1e6:.1f}M tokens in {len(idx):,} rows; {sft_steps:,} steps")
    sft_ckpt = os.path.join(OUT, "sft.pt")
    run_workers({"mode": "sft", "qa_dir": qa_dir, "data": sft_npz, "init": pre_ckpt, "steps": max(10, sft_steps),
                 "warm": 50, "lr": SFT_LR, "out": sft_ckpt, "save_every_s": 1800, "log_every": 5 if SMOKE else 50,
                 "micro": sft_micro, "accum": sft_accum})
    log("instruction tuning done")

    # 3. Grade, then export the GGUF for the app.
    report = grade(qa_dir, sft_ckpt, tok_path, bit_test, 3 if SMOKE else 15)
    json.dump(report, open(os.path.join(OUT, "report.json"), "w"), ensure_ascii=False, indent=1)
    work = os.path.join(TMP, "export")
    os.makedirs(work, exist_ok=True)
    shutil.copy(sft_ckpt, os.path.join(work, "ckpt.pt"))     # /kaggle/working and /tmp are different disks
    tok.save(os.path.join(work, "tokenizer.json"))
    gguf_out = os.path.join(OUT, f"bit-{SIZE}.gguf")
    sh(f"cd {qa_dir} && {sys.executable} bit10m.py gguf --size {SIZE} --work {work} --quant q8q5 --out {gguf_out} "
       f"--gguf-py /nonexistent")
    import torch as _t
    sd = _t.load(os.path.join(work, "ckpt.pt"), map_location="cpu", weights_only=False)["model"]
    _t.save({"model": {k: v.half() for k, v in sd.items()}}, os.path.join(OUT, f"bit-{SIZE}-fp16.pt"))
    if os.path.exists(pre_ckpt):
        os.remove(pre_ckpt)
    log(f"done: {gguf_out} ({os.path.getsize(gguf_out) / 1e6:.0f} MB)")


def measure_in_child(qa_dir):
    out = subprocess.run([sys.executable, os.path.abspath(__file__), "--measure", qa_dir],
                         capture_output=True, text=True, env=os.environ.copy())
    if out.returncode != 0:
        print(out.stdout[-3000:], out.stderr[-3000:], flush=True)
        raise RuntimeError("speed measurement failed")
    return tuple(json.loads(out.stdout.strip().splitlines()[-1]))


if __name__ == "__main__":
    if len(sys.argv) > 2 and sys.argv[1] == "--measure":
        print(json.dumps(list(measure_speed(sys.argv[2]))), flush=True)
    else:
        main()
