#!/usr/bin/env python3
"""
Bit 3B, step 1 of 2 (Kaggle, 2 x T4): cut Qwen3.5-4B down to a 3B, and record what the uncut model predicts so the
3B can learn from it in step 2 (bit1b_kaggle.py with BIT_PREP pointing at this run's output).

1. Measure Qwen3.5-4B on Bit's kind of text and on general web text: how much each layer changes the hidden state
   (block influence: 1 - cosine(input, output)), and how much each MLP neuron contributes (mean |activation| times
   the size of the output weights it feeds).
2. Try several cuts that all come to at most PREP_LIMIT (3.10B) parameters in the language model: dropping
   PREP_DROPS (0 to 8) of the least important layers (or one whole 4-layer block) and narrowing every MLP to fit. Each is scored on the MMLU
   *validation* questions (the benchmark uses the separate test set) and on the loss on held-out Bit answers and web
   text, with nothing retrained yet.
3. Write the best cut as bit-3b-base (Hugging Face format; vision tower and MTP head kept).
4. Build Bit 3B's training data (bit1b_kaggle.build_examples, plus ~8M tokens of FineWeb-Edu and Spanish FineWeb-2
   web text), and run the uncut Qwen3.5-4B over all of it, keeping its 16 likeliest next tokens and their
   log-probabilities at every position (kd_idx_R.npy, kd_lp_R.npy, kd_index.npy).

    BIT_SMOKE=1 BIT_BASE=/path/Qwen3.5-0.8B PREP_LIMIT=0.6e9 python3 bit3b_prep_kaggle.py     # quick check on a CPU
"""
import glob
import json
import os
import pickle
import random
import subprocess
import sys
import time

import numpy as np

os.environ.setdefault("BIT_BASE", "Qwen/Qwen3.5-4B")
os.environ.setdefault("BIT_NAME", "Bit 3B")
os.environ.setdefault("BIT_BASE_NAME", "a cut-down Qwen3.5-4B")
os.environ.setdefault("BIT_BASE_FP16", "1")
os.environ.setdefault("BIT_TEACHER_REPEAT", "1")
os.environ.setdefault("BIT_TMP", "/tmp/bit3b")
QA = os.path.dirname(os.path.abspath(__file__))
if QA not in sys.path:
    sys.path.insert(0, QA)
import bit1b_kaggle as bk  # noqa: E402

OUT, TMP, SMOKE, log = bk.OUT, bk.TMP, bk.SMOKE, bk.log
LIMIT = float(os.environ.get("PREP_LIMIT", "3.10e9"))          # language-model parameters, embeddings included
GENERAL = int(float(os.environ.get("PREP_GENERAL_TOKENS", "1e5" if SMOKE else "8e6")))
HOURS = float(os.environ.get("PREP_HOURS", "1" if SMOKE else "6.2"))
TOPK = 16
DROPS = [int(n) for n in os.environ.get("PREP_DROPS", "0,2,4,6,8").split(",")]   # candidate cuts: layers dropped
# PREP_CUT_ONLY=1: measure, try the candidates and write the best cut (as PREP_CUT_DIR), nothing else; training then
# reuses an earlier prep run's data and teacher predictions (BIT_CUT in bit1b_kaggle.py).
CUT_ONLY = os.environ.get("PREP_CUT_ONLY") == "1"
CUT_DIR = os.environ.get("PREP_CUT_DIR", "bit-3b-base")
STEP = 256                                                    # MLP widths are multiples of this (k-quants need 256)


def sh(cmd):
    log("$", cmd)
    subprocess.run(cmd, shell=True, check=True)


# ---------------------------------------------------------------------------
# Text
# ---------------------------------------------------------------------------

def general_text(tok, n_tokens):
    """Web text, one example per document (128 to 1,024 tokens): FineWeb-Edu (English) and FineWeb-2 (Spanish),
    read a row group at a time so only what is used is downloaded."""
    import pyarrow.parquet as pq
    from huggingface_hub import HfFileSystem
    fs = HfFileSystem()
    out = []
    for path, share, tag in [("datasets/HuggingFaceFW/fineweb-edu/sample/10BT/000_00000.parquet", 0.85, "general en"),
                             ("datasets/HuggingFaceFW/fineweb-2/data/spa_Latn/train/000_00000.parquet", 0.15,
                              "general es")]:
        want, got = int(n_tokens * share), 0
        try:
            with fs.open(path, "rb", block_size=16 << 20) as f:
                for b in pq.ParquetFile(f).iter_batches(batch_size=256, columns=["text"]):
                    for ids in tok(b.column(0).to_pylist(), add_special_tokens=False)["input_ids"]:
                        if len(ids) < 128:
                            continue
                        ids = ids[:1024]
                        out.append((np.array(ids[:1], np.int32), np.array(ids[1:], np.int32), tag))
                        got += len(ids)
                        if got >= want:
                            break
                    if got >= want:
                        break
        except Exception as e:
            log(f"WARNING: web text from {path} failed: {type(e).__name__}: {e}")
        log(f"{tag}: {got:,} tokens")
    return out


def teacher_rows(tok, n, skip=0):
    """(prompt ids, answer ids) from the teacher's answers, rendered the way training renders a one-turn chat."""
    paths = glob.glob(bk.TEACHER, recursive=True)
    rows = [json.loads(line) for p in paths for line in open(p, encoding="utf-8")]
    rows = [r for r in rows if r.get("q") and r.get("a") and "<think>" not in r["a"]]
    random.Random(5).shuffle(rows)
    end = tok.convert_tokens_to_ids("<|im_end|>")
    out = []
    for r in rows[skip:skip + n]:
        x = tok(bk.render([{"role": "user", "content": r["q"]}]), add_special_tokens=False)["input_ids"]
        y = tok(r["a"].strip(), add_special_tokens=False)["input_ids"][:768] + [end]
        out.append((x, y))
    return out


def mmlu_val(tok, n):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    f = hf_hub_download("cais/mmlu", "all/validation-00000-of-00001.parquet", repo_type="dataset",
                        local_dir=os.path.join(TMP, "mmlu"))
    rows = pq.read_table(f).to_pylist()
    random.Random(0).shuffle(rows)
    out = []
    for r in rows[:n]:
        subj = r["subject"].replace("_", " ")
        q = (f"The following are multiple choice questions (with answers) about {subj}.\n\n{r['question'].strip()}\n"
             + "".join(f"{'ABCD'[i]}. {c}\n" for i, c in enumerate(r["choices"])) + "Answer:")
        out.append((tok(q, add_special_tokens=False)["input_ids"], int(r["answer"])))
    return out


# ---------------------------------------------------------------------------
# GPU workers
# ---------------------------------------------------------------------------

def setup(rank, world, cfg):
    import torch
    bk.T0 = cfg["t0"]
    dist = None
    if world > 1:
        import torch.distributed as dist
        os.environ.setdefault("MASTER_ADDR", "127.0.0.1")
        os.environ.setdefault("MASTER_PORT", str(cfg["port"]))
        dist.init_process_group("nccl", rank=rank, world_size=world)
    dev = torch.device(f"cuda:{rank}" if torch.cuda.is_available() else "cpu")
    if dev.type == "cuda":
        torch.cuda.set_device(dev)
    bk.BASE_DIR = cfg["base"]
    model, lm = bk.load_model(dev)
    model.eval()
    return torch, dist, dev, model, lm


def batches(lens, budget):
    """Index lists of similar length whose padded size stays within budget tokens."""
    order = sorted(range(len(lens)), key=lambda i: -lens[i])
    i = 0
    while i < len(order):
        b = max(1, budget // max(1, lens[order[i]]))
        yield order[i:i + b]
        i += b


def oom_split(torch, fn, b):
    """fn(b), or, if the GPU runs out of memory, fn on each half of b (fn must not change anything before it fails)."""
    try:
        fn(b)
        return
    except torch.cuda.OutOfMemoryError:
        if len(b) == 1:
            raise
    torch.cuda.empty_cache()
    oom_split(torch, fn, b[:len(b) // 2])
    oom_split(torch, fn, b[len(b) // 2:])


def run(torch, lm, dev, seqs, pad):
    L = max(len(s) for s in seqs)
    x = torch.full((len(seqs), L), pad, dtype=torch.long)
    for i, s in enumerate(seqs):
        x[i, :len(s)] = torch.as_tensor(s)
    with torch.no_grad(), torch.autocast(dev.type, dtype=torch.float16, enabled=dev.type == "cuda"):
        return lm(input_ids=x.to(dev), use_cache=False).last_hidden_state


def measure(rank, world, cfg):
    """Block influence and MLP neuron importance on the calibration text, then each candidate cut's scores."""
    torch, dist, dev, model, lm = setup(rank, world, cfg)
    import torch.nn.functional as F
    d = pickle.load(open(cfg["calib"], "rb"))
    pad, W = d["pad"], lm.embed_tokens.weight.detach()
    layers = lm.layers
    L, FF = len(layers), layers[0].mlp.down_proj.in_features
    st = {"on": True, "skip": set(), "mask": {}}
    bi = torch.zeros(L, dtype=torch.float64, device=dev)
    act = torch.zeros(L, FF, dtype=torch.float64, device=dev)
    saved = {}

    def pre(i):
        def f(m, args, kwargs):
            saved[i] = args[0] if args else kwargs["hidden_states"]
        return f

    def post(i):
        def f(m, args, kwargs, out):
            h_in = saved.pop(i)
            ho = out[0] if isinstance(out, tuple) else out
            if st["on"]:
                bi[i] += (1 - F.cosine_similarity(h_in.float(), ho.float(), dim=-1)).sum().double()
            if i in st["skip"]:
                return (h_in,) + tuple(out[1:]) if isinstance(out, tuple) else h_in
        return f

    def down(i):
        def f(m, args):
            a = args[0]
            if st["on"]:
                act[i] += a.detach().float().abs().reshape(-1, FF).sum(0).double()
            mk = st["mask"].get(i)
            if mk is not None:
                return (a * mk.to(a.dtype),)
        return f
    for i, layer in enumerate(layers):
        layer.register_forward_pre_hook(pre(i), with_kwargs=True)
        layer.register_forward_hook(post(i), with_kwargs=True)
        layer.mlp.down_proj.register_forward_pre_hook(down(i))

    # 1. Statistics, one unpadded sequence at a time (padding would count in the averages).
    calib = d["calib"][rank::world]
    n_tok = 0
    for k, s in enumerate(calib):
        run(torch, lm, dev, [s], pad)
        n_tok += len(s)
        if rank == 0 and k % 50 == 0:
            log(f"measuring: {k}/{len(calib)} sequences on each GPU")
    tot = torch.tensor([float(n_tok)], device=dev, dtype=torch.float64)
    if dist:
        for t in (bi, act, tot):
            dist.all_reduce(t)
    bi_c, act_c = (bi / tot).cpu(), (act / tot).cpu()
    dn = torch.stack([layers[i].mlp.down_proj.weight.detach().float().norm(dim=0).cpu().double() for i in range(L)])
    imp = act_c * dn
    if rank == 0:
        torch.save({"bi": bi_c, "act": act_c, "down_norm": dn, "tokens": int(tot.item())}, cfg["stats"])
        log(f"measured on {int(tot.item()):,} tokens; block influence: "
            + " ".join(f"{i}:{float(b):.3f}" for i, b in enumerate(bi_c)))
    st["on"] = False

    # 2. Candidate cuts, all within LIMIT parameters.
    H = lm.config.hidden_size
    per_layer = [sum(p.numel() for n, p in layers[i].named_parameters() if not n.startswith("mlp.")) for i in range(L)]
    other = sum(p.numel() for n, p in lm.named_parameters() if not n.startswith("layers."))

    def fit(dropped):
        kept = [i for i in range(L) if i not in dropped]
        room = LIMIT - other - sum(per_layer[i] for i in kept)
        return min(FF, int(room // (3 * H * len(kept)) // STEP * STEP))

    def params(dropped, ffn):
        kept = [i for i in range(L) if i not in dropped]
        return other + sum(per_layer[i] for i in kept) + 3 * H * ffn * len(kept)
    order = sorted(range(2, L - 1), key=lambda i: float(bi_c[i]))
    cands = [{"name": "uncut", "dropped": [], "ffn": FF}]
    for n_drop in DROPS:
        dr = sorted(order[:n_drop])
        cands.append({"name": f"drop {n_drop} layers", "dropped": dr, "ffn": fit(dr)})
    if L % 4 == 0 and L >= 12:
        g = min(range(1, L // 4 - 1), key=lambda g: float(bi_c[4 * g:4 * g + 4].sum()))
        dr = list(range(4 * g, 4 * g + 4))
        cands.append({"name": f"drop block {g} (layers {dr[0]}-{dr[-1]})", "dropped": dr, "ffn": fit(dr)})
    for c in cands:
        c["params"] = params(c["dropped"], c["ffn"])

    def nll(pairs, skip_prompt):
        tot = [0.0, 0]

        def one(b):
            h = run(torch, lm, dev, [list(pairs[j][0]) + list(pairs[j][1]) for j in b], pad)
            got = [0.0, 0]
            for r, j in enumerate(b):
                x, y = pairs[j]
                s = list(x) + list(y)
                a = len(x) - 1 if skip_prompt else 0
                for c in range(a, len(s) - 1, 512):
                    e = min(len(s) - 1, c + 512)
                    tgt = torch.as_tensor(s[c + 1:e + 1], device=dev)
                    lp = torch.log_softmax((h[r, c:e].to(W.dtype) @ W.T).float(), -1)
                    got[0] -= float(lp.gather(1, tgt[:, None]).sum())
                    got[1] += len(tgt)
            tot[0] += got[0]
            tot[1] += got[1]
        for b in batches([len(x) + len(y) for x, y in pairs], 4096):
            oom_split(torch, one, b)
        return tot[0] / max(1, tot[1])

    letters = [d["letters"][c] for c in "ABCD"]
    res = []
    for c in cands[rank::world]:
        st["skip"] = set(c["dropped"])
        st["mask"] = {}
        if c["ffn"] < FF:
            for i in range(L):
                mk = torch.zeros(FF, device=dev)
                mk[torch.topk(imp[i], c["ffn"]).indices.to(dev)] = 1
                st["mask"][i] = mk
        right = [0]
        mm = d["mmlu"]

        def quiz(b):
            h = run(torch, lm, dev, [mm[j][0] for j in b], pad)
            right[0] += sum(int((h[r, len(mm[j][0]) - 1].to(W.dtype) @ W[letters].T).float().argmax()) == mm[j][1]
                            for r, j in enumerate(b))
        for b in batches([len(q) for q, _ in mm], 6144):
            oom_split(torch, quiz, b)
        c["mmlu_val"] = right[0] / len(mm)
        c["bit_loss"] = nll(d["bit_eval"], True)
        c["web_loss"] = nll(d["web_eval"], False)
        log(f"[GPU {rank}] {c['name']}: {c['params'] / 1e9:.2f}B, MLP {c['ffn']}, dropped {c['dropped']}: "
            f"MMLU-val {c['mmlu_val']:.1%}, Bit answer loss {c['bit_loss']:.3f}, web text loss {c['web_loss']:.3f}")
        res.append(c)
    json.dump(res, open(os.path.join(TMP, f"cands_{rank}.json"), "w"))
    if dist:
        dist.barrier()
        dist.destroy_process_group()


def teacher(rank, world, cfg):
    """The uncut model's 16 likeliest next tokens (ids, log-probs) at every position of every training example."""
    torch, dist, dev, model, lm = setup(rank, world, cfg)
    from numpy.lib.format import open_memmap
    data = pickle.load(open(cfg["data"], "rb"))
    ex, pad = data["train"], data["pad"]
    W = lm.embed_tokens.weight.detach()
    mine = list(range(rank, len(ex), world))[:(150 if SMOKE else None)]
    n_pos = [len(ex[i][0]) + len(ex[i][1]) - 1 for i in mine]
    total = sum(n_pos)
    I = open_memmap(os.path.join(OUT, f"kd_idx_{rank}.npy"), "w+", np.int32, (max(1, total), TOPK))
    P = open_memmap(os.path.join(OUT, f"kd_lp_{rank}.npy"), "w+", np.float16, (max(1, total), TOPK))
    index = np.full((len(ex), 2), -1, np.int64)
    off, done, t0, deadline = 0, 0, time.time(), cfg["deadline"]

    def do(b):
        """The whole micro-batch on the GPU first, then written out, so running out of memory changes nothing."""
        nonlocal off, done
        h = run(torch, lm, dev, [np.concatenate([ex[mine[j]][0], ex[mine[j]][1]]) for j in b], pad)
        res = []
        for r, j in enumerate(b):
            ks, vs = [], []
            for c in range(0, n_pos[j], 512):
                hs = h[r, c:min(n_pos[j], c + 512)]
                v, k = torch.log_softmax((hs.to(W.dtype) @ W.T).float(), -1).topk(TOPK, dim=-1)
                ks.append(k.int().cpu().numpy())
                vs.append(v.half().cpu().numpy())
            res.append((j, np.concatenate(ks), np.concatenate(vs)))
        del h
        for j, k, v in res:
            n = n_pos[j]
            I[off:off + n] = k
            P[off:off + n] = v
            index[mine[j]] = (off, n)
            off += n
            done += n
    last = time.time()
    for b in batches([n + 1 for n in n_pos], 8192 if dev.type == "cuda" else 2048):
        if time.time() > deadline:
            log(f"[GPU {rank}] out of time: {done:,} of {total:,} positions have the teacher's predictions")
            break
        oom_split(torch, do, b)
        if rank == 0 and time.time() - last > 300:
            last = time.time()
            rate = done / (last - t0)
            log(f"teacher: {done:,}/{total:,} positions on GPU 0 ({rate:,.0f}/s, ~{(total - done) / rate / 60:.0f} min left)")
    I.flush()
    P.flush()
    np.save(os.path.join(TMP, f"kd_index_{rank}.npy"), index)
    log(f"[GPU {rank}] teacher done: {done:,} positions in {(time.time() - t0) / 60:.0f} min")
    if dist:
        dist.barrier()
        dist.destroy_process_group()


def spawn(fn, cfg):
    import torch
    world = max(1, torch.cuda.device_count())
    cfg = dict(cfg, t0=bk.T0, port=29500 + random.randint(0, 999))
    if world > 1:
        import torch.multiprocessing as mp
        mp.spawn(fn, args=(world, cfg), nprocs=world, join=True)
    else:
        fn(0, 1, cfg)
    return world


def main():
    t_end = bk.T0 + HOURS * 3600
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    if not os.environ.get("BIT_QA_DIR"):
        sh(f"{sys.executable} -m pip install -q transformers==5.26.0 safetensors wordfreq nltk tokenizers pyarrow "
           f"huggingface_hub requests")
    import torch
    from transformers import AutoTokenizer
    sys.path.insert(0, QA)
    import bit3b_prune as bp
    if os.path.isdir(bk.BASE):
        base = bk.BASE
    else:
        from huggingface_hub import snapshot_download
        base = snapshot_download(bk.BASE, local_dir=os.path.join(TMP, "base"))
    tok = AutoTokenizer.from_pretrained(base)
    pad = tok.convert_tokens_to_ids("<|endoftext|>")
    log(f"base: {base}; {torch.cuda.device_count()} GPU(s); limit {LIMIT / 1e9:.2f}B parameters")

    web = general_text(tok, GENERAL + (60_000 if SMOKE else 400_000))
    random.Random(2).shuffle(web)
    n_web_cal = 8 if SMOKE else 192
    web_eval, web_cal, web_train = web[:n_web_cal // 2], web[n_web_cal // 2:n_web_cal + n_web_cal // 2], \
        web[n_web_cal + n_web_cal // 2:]
    n_bit = 8 if SMOKE else 300
    bit_cal = teacher_rows(tok, n_bit)
    bit_eval = teacher_rows(tok, n_bit, skip=n_bit)
    letters = {c: tok(" " + c, add_special_tokens=False)["input_ids"][0] for c in "ABCD"}
    calib = [list(x) + list(y) for x, y in bit_cal] + [list(x) + list(y) for x, y, _ in web_cal]
    calib_path, stats_path = os.path.join(TMP, "calib.pkl"), os.path.join(OUT, "prune_stats.pt")
    pickle.dump({"calib": calib, "bit_eval": bit_eval, "web_eval": [(x, y) for x, y, _ in web_eval],
                 "mmlu": mmlu_val(tok, 24 if SMOKE else 10 ** 6), "letters": letters, "pad": pad},
                open(calib_path, "wb"))
    log(f"calibration: {len(calib)} sequences, {sum(map(len, calib)):,} tokens")

    world = spawn(measure, {"base": base, "calib": calib_path, "stats": stats_path})
    cands = sorted([c for r in range(world) for c in json.load(open(os.path.join(TMP, f"cands_{r}.json")))],
                   key=lambda c: c["params"], reverse=True)
    cut = [c for c in cands if c["name"] != "uncut"]
    top = max(c["mmlu_val"] for c in cut)
    best = min([c for c in cut if c["mmlu_val"] >= top - 0.01], key=lambda c: c["bit_loss"] + c["web_loss"])
    log("chosen: " + best["name"])
    st = torch.load(stats_path)
    cut_dir = os.path.join(OUT, CUT_DIR)
    n_params = bp.write_cut(base, cut_dir, best["dropped"], st["act"] * st["down_norm"], best["ffn"])
    json.dump({"candidates": cands, "chosen": best["name"], "language_model_parameters": n_params,
               "limit": LIMIT}, open(os.path.join(OUT, "prep.json"), "w"), indent=1)
    if CUT_ONLY:
        log("done (cut only)")
        return

    # Bit 3B's training data, the same builder as Bit 1B/2B/4B (its size answers use the cut model's count).
    P, B = bk.load_helpers(QA)
    src = os.environ.get("BIT_SRC") or os.path.join(TMP, "src")
    if not os.environ.get("BIT_SRC"):
        sh(f"{sys.executable} {QA}/bit10m_sources.py --src {src}")
    bk.BASE_DIR = cut_dir
    ex, held, rag_test = bk.build_examples(tok, P, B, QA, src, random.Random(0))
    ex = ex + web_train
    random.Random(1).shuffle(ex)
    log(f"with web text: {len(ex):,} examples, {sum(len(x) + len(y) for x, y, _ in ex) / 1e6:.1f}M tokens")
    data_path = os.path.join(OUT, "data.pkl")
    pickle.dump({"train": ex, "held": held, "rag_test": rag_test, "samples": bk.SAMPLES, "pad": pad},
                open(data_path, "wb"))

    world = spawn(teacher, {"base": base, "data": data_path, "deadline": t_end - (5 if SMOKE else 20) * 60})
    index = np.full((len(ex), 3), -1, np.int64)
    for r in range(world):
        part = np.load(os.path.join(TMP, f"kd_index_{r}.npy"))
        ok = part[:, 1] >= 0
        index[ok, 0] = r
        index[ok, 1:] = part[ok]
    np.save(os.path.join(OUT, "kd_index.npy"), index)
    log(f"teacher predictions for {int((index[:, 2] >= 0).sum()):,} of {len(ex):,} examples")
    log("done")


if __name__ == "__main__":
    main()
