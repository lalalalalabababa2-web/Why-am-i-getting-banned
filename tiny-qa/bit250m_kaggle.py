#!/usr/bin/env python3
"""
Bit 250M on a Kaggle GPU: exactly 250,000,000 parameters, trained start to finish in one session.

  1. pretrain on general English and Spanish text: FineWeb-Edu, FineWeb-2 (Spanish), Wikipedia
  2. instruction-tune on Bit's questions (meanings, translations, maths typed any way, spelling,
     Wikipedia "What is X?") plus open chat data (OpenAssistant oasst2 en/es, Dolly 15k, Spanish Alpaca)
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
MICRO, ACCUM = (2, 2) if SMOKE else (4, 8)          # per GPU: 4 x 1024 tokens, 8 accumulations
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
        files["web_en"] = [hf("HuggingFaceFW/fineweb-edu", f"sample/10BT/00{i}_00000.parquet") for i in range(2)]
        files["web_es"] = [hf("HuggingFaceFW/fineweb-2", "data/spa_Latn/train/000_00000.parquet")]
    return files


SHARE = {"web_en": 0.55, "web_es": 0.27, "wiki_en": 0.06, "wiki_es": 0.12}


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
    items = [(q.strip(), a.strip(), c) for q, a, c in items if q and a and len(q) < 2000 and len(a) < 2500]
    rng.shuffle(items)
    return items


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
                    logits = net(x, pos, mask=mask)
                loss = F.cross_entropy(logits.float().view(-1, B.V), y.reshape(-1), ignore_index=-100) / ACCUM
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

GENERAL = ["What is love?", "20+20", "20×20", "What is 15*3?", "100/4", "¿Cuánto es 9×8?",
           "What does dog mean?", "¿Qué significa perro?", "How do you say house in Spanish?",
           "¿Cómo se dice libro en inglés?", "What is the capital of Japan?", "Who was Albert Einstein?",
           "What is photosynthesis?", "Explain gravity in one sentence.", "Write a haiku about the sea.",
           "¿Qué es la fotosíntesis?", "Háblame de Madrid.", "¿Quién fue Cristóbal Colón?",
           "Give me three tips to sleep better.", "What does blorptax mean?", "Who made you?", "How many parameters do you have?"]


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
        right = sum(B.answer(model, tok, q)[0].strip() == a for q, a in rows)
        report[c] = [right, len(rows)]
    samples = {q: B.answer(model, tok, q, max_new=160)[0] for q in GENERAL}
    tot = [sum(v[0] for v in report.values()), sum(v[1] for v in report.values())]
    log(f"held-out: {tot[0]}/{tot[1]} = {100 * tot[0] / max(1, tot[1]):.1f}% exact")
    for c, (r, n) in sorted(report.items(), key=lambda kv: -kv[1][0] / kv[1][1]):
        log(f"  {c:<26}{r:>4}/{n:<4}")
    for q, a in samples.items():
        log(f"  Q: {q}\n             A: {a}")
    return {"held_out": report, "total": tot, "samples": samples}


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
        f"{torch.cuda.device_count()} GPU(s): {[torch.cuda.get_device_name(i) for i in range(torch.cuda.device_count())]}; "
        f"budget {HOURS} h")

    src = os.environ.get("BIT_SRC") or os.path.join(TMP, "src")
    sh(f"{sys.executable} {qa_dir}/bit10m_sources.py --src {src} --wiki")
    rng = random.Random(0)
    bit_train, bit_test = bit_questions(B, src, rng)
    chat = chat_data(rng)
    log(f"Bit questions: {len(bit_train):,} train, {len(bit_test):,} held out; chat examples: {len(chat):,}")
    files = corpus_files(src)

    # Tokenizer: 33,113 tokens (250M), every digit its own token, <|q|> <|a|> <|end|> = 0, 1, 2.
    qa_texts = [q + "\n" + a for q, a, _ in bit_train[:200000]] + [q + "\n" + a for q, a, _ in chat[:40000]]
    tok = B.train_tokenizer(tokenizer_sample(files, qa_texts, TOK_CHARS))
    tok_path = os.path.join(OUT, "tokenizer.json")
    tok.save(tok_path)
    log(f"tokenizer: {tok.get_vocab_size():,} tokens")

    # Plan: how fast it trains and tokenizes decides how much text it reads.
    step_s, mem, micro, accum = measure_speed(qa_dir)
    world = max(1, torch.cuda.device_count())
    per_step = micro * accum * SEQ_PRE * world
    tps = per_step / step_s * (0.9 if world > 1 else 1.0)
    rate = tokenize_rate(tok, files)
    avail = left() - RESERVE_MIN * 60
    pre_s = avail / (1 + tps / rate)
    total_tokens = int(tps * pre_s * 1.05)
    log(f"speed: {step_s:.2f} s/step on one GPU ({mem:.1f} GB), ~{tps:,.0f} tokens/s on {world}; tokenizer "
        f"{rate:,.0f} tokens/s; plan: read {total_tokens / 1e6:,.0f}M tokens over {pre_s / 3600:.1f} h")
    data = tokenize_corpus(tok, files, total_tokens, B)

    # 1. Pretraining.
    pre_steps = max(20, int((left() - RESERVE_MIN * 60) * tps / per_step))
    pre_ckpt = os.path.join(OUT, "pretrain.pt")
    run_workers({"mode": "pretrain", "qa_dir": qa_dir, "data": [(p, n) for p, n in data.values() if n > SEQ_PRE * 4],
                 "steps": pre_steps, "warm": min(300, pre_steps // 10 + 1), "lr": 6e-4,
                 "out": pre_ckpt, "save_every_s": 1800, "log_every": 5 if SMOKE else 100,
                 "micro": micro, "accum": accum})
    log("pretraining done")

    # 2. Instruction tuning on Bit's questions and chat data, each answer graded, each example on its own.
    ex = []
    for q, a, _ in bit_train + chat[: (3000 if SMOKE else 60000)]:
        x = [B.Q_ID] + tok.encode(q).ids[:384] + [B.A_ID]
        y = tok.encode(a).ids[:512] + [B.END_ID]
        if len(x) + len(y) <= SEQ_SFT:
            ex.append((x, y))
    B.SEQ = SEQ_SFT
    idx, tgt, pos, seg = B.pack(ex, random.Random(1))
    sft_npz = os.path.join(TMP, "sft.npz")
    np.savez(sft_npz, idx=idx, tgt=tgt, pos=pos, seg=seg)
    sft_tokens = sum(len(x) + len(y) for x, y in ex)
    sft_budget_s = max(60.0, left() - (2 if SMOKE else 30) * 60)
    sft_steps = int(min(sft_budget_s / (step_s * 1.25), 2.0 * len(idx) / (micro * world * accum)))
    log(f"instruction tuning: {len(ex):,} examples, {sft_tokens / 1e6:.1f}M tokens in {len(idx):,} rows; {sft_steps:,} steps")
    sft_ckpt = os.path.join(OUT, "sft.pt")
    run_workers({"mode": "sft", "qa_dir": qa_dir, "data": sft_npz, "init": pre_ckpt, "steps": max(10, sft_steps),
                 "warm": 50, "lr": 1e-4, "out": sft_ckpt, "save_every_s": 1800, "log_every": 5 if SMOKE else 50,
                 "micro": micro, "accum": accum})
    log("instruction tuning done")

    # 3. Grade, then export the GGUF for the app.
    report = grade(qa_dir, sft_ckpt, tok_path, bit_test, 3 if SMOKE else 15)
    json.dump(report, open(os.path.join(OUT, "report.json"), "w"), ensure_ascii=False, indent=1)
    work = os.path.join(TMP, "export")
    os.makedirs(work, exist_ok=True)
    os.replace(sft_ckpt, os.path.join(work, "ckpt.pt"))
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


if __name__ == "__main__":
    main()
