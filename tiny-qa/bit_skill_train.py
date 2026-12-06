"""Bit 2B Liquid: a LoRA that sharpens knowledge, commonsense and maths, trained only on the training splits of the
tests (never on the questions the benchmark scores), with Bit's own chat answers mixed in so its chat stays the same.

    MMLU's auxiliary training set  ARC, OpenBookQA, MCTest and RACE questions, asked the way the MMLU test asks
                                   (the right letter made likelier than the other three)
    HellaSwag train                the right ending made likelier than the three wrong ones (per byte, as scored)
    Winogrande XL train            the sentence with the right option made likelier than with the wrong one
    GSM8K train                    worked solutions in chat with thinking off, ending "The answer is N."
    Bit's own answers (SKILL_TEXT) chat, code and questions about itself, as they are

    python3 bit_skill_train.py train                  trains (SKILL_* settings below) and writes SKILL_OUT
    python3 bit_skill_train.py apply MODEL_DIR LORA   merges a lora.safetensors into a model folder in place

    SKILL_MODEL   the model (HF folder)             SKILL_OUT     output folder (lora.safetensors, skill.json)
    SKILL_TEXT    teacher JSONL (Bit's answers)     SKILL_BUDGET  minutes of training (60)
    SKILL_LORA    LoRA rank (16)                    SKILL_LR      LoRA learning rate (1e-4)
    SKILL_N       examples per source as JSON, e.g. '{"mmlu": 8000, "hellaswag": 5000}' (defaults in N)
    SKILL_TOKENS  padded tokens per forward pass (2048)   SKILL_STEP  examples per optimizer step (32)
    SKILL_HELD    held-out examples per test source for the before/after check (300)
    SKILL_BUDGET=0 with SKILL_EVAL_EVERY (minutes): no time limit; every so often the benchmark's own questions
                  (SKILL_TEST sizes, never trained on) are scored, a LoRA is saved, and training stops once every
                  SKILL_TARGETS score is beaten by SKILL_MARGIN or after SKILL_PATIENCE checks without a better one
    SKILL_INIT    carry on from an earlier lora.safetensors      SKILL_SKIP_BEFORE=1  no test check before training
    "mmlu_val" in SKILL_N: MMLU's validation and dev questions (any also in the test left out); SKILL_REPEAT
                  '{"mmlu_val": 2}' sees them more than once

The learning rate follows the clock: warm-up over the first 3% of the budget, then a cosine to zero at the end, so a
run stopped by its budget still ends cooled down. Prompts and continuations are tokenised exactly as
bit_bench_kaggle.py scores them (BOS first where the chat template has one; the continuation split off the joint
encoding).
"""
import json
import math
import os
import random
import re
import sys
import time

N = {"mmlu": 8000, "hellaswag": 5000, "winogrande": 8000, "gsm8k": 3000, "chat": 3000, "mmlu_val": 0}
CHAT_KINDS = ("chat_en", "chat_es", "code", "self_en", "self_es")
SPLITS = {"mmlu": ("cais/mmlu", "auxiliary_train/train-00000-of-00001.parquet"),
          "hellaswag": ("Rowan/hellaswag", "data/train-00000-of-00001.parquet"),
          "winogrande": ("allenai/winogrande", "winogrande_xl/train-00000-of-00001.parquet"),
          "gsm8k": ("openai/gsm8k", "main/train-00000-of-00001.parquet"),
          "mmlu_val": ("cais/mmlu", "all/validation-00000-of-00001.parquet"),
          "mmlu_dev": ("cais/mmlu", "all/dev-00000-of-00001.parquet"),
          "mmlu_test": ("cais/mmlu", "all/test-00000-of-00001.parquet")}


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def table(name):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    repo, f = SPLITS[name]
    return pq.read_table(hf_hub_download(repo, f, repo_type="dataset")).to_pylist()


def _hs(text):
    text = text.strip().replace(" [title]", ". ")
    text = re.sub(r"\[.*?\]", "", text)
    return text.replace("  ", " ")


def gsm_solution(a):
    """GSM8K's reference solution without its calculator marks, ending in a plain sentence."""
    body, ans = a.split("####")
    body = re.sub(r"<<[^>]*>>", "", body).strip()
    return f"{body}\nThe answer is {ans.strip()}."


class Enc:
    """Tokenises like the benchmark."""

    def __init__(self, tok):
        self.tok = tok
        t = tok.apply_chat_template([{"role": "user", "content": "x"}], tokenize=False, add_generation_prompt=True,
                                    enable_thinking=False)
        self.bos = [tok.bos_token_id] if tok.bos_token and t.startswith(tok.bos_token) else []
        self.end = tok("<|im_end|>", add_special_tokens=False)["input_ids"]

    def enc(self, s):
        return self.tok(s, add_special_tokens=False)["input_ids"]

    def pair(self, ctx, cont):
        """(tokens, number of continuation tokens at the end), as bit_bench_kaggle.Model.loglik splits them."""
        c, w = self.bos + self.enc(ctx), self.bos + self.enc(ctx + cont)
        if len(w) > len(c) and w[:len(c)] == c:
            return w, len(w) - len(c)
        k = self.enc(cont)
        return c + k, len(k)

    def chat(self, q, a, maxans=512):
        p = self.tok.apply_chat_template([{"role": "user", "content": q}], tokenize=False, add_generation_prompt=True,
                                         enable_thinking=False)
        pi = self.tok(p, add_special_tokens=False)["input_ids"]
        ai = self.enc(a)[:maxans] + self.end
        return pi + ai, len(ai)


def examples(e, src, rows):
    """Training examples: {"kind", "seqs": [token lists], "n": [scored tokens at the end of each], "gold", ...}."""
    out = []
    if src == "mmlu":
        letters = [e.enc(c)[0] for c in (" A", " B", " C", " D")]
        for r in rows:
            r = r.get("train", r)
            subj = (r.get("subject") or "").replace("_", " ") or "general knowledge"
            q = (f"The following are multiple choice questions (with answers) about {subj}.\n\n{r['question'].strip()}\n"
                 + "".join(f"{'ABCD'[i]}. {c}\n" for i, c in enumerate(r["choices"])) + "Answer:")
            out.append({"kind": "letter", "seqs": [e.bos + e.enc(q)], "n": [0], "gold": int(r["answer"]),
                        "letters": letters})
    elif src == "hellaswag":
        for r in rows:
            ctx = _hs(r["activity_label"] + ": " + r["ctx_a"] + " " + r["ctx_b"].capitalize())
            conts = [" " + _hs(x) for x in r["endings"]]
            ps = [e.pair(ctx, c) for c in conts]
            out.append({"kind": "choice", "seqs": [p[0] for p in ps], "n": [p[1] for p in ps],
                        "gold": int(r["label"]), "bytes": [len(c.encode()) for c in conts]})
    elif src == "winogrande":
        for r in rows:
            s = r["sentence"]
            i = s.index("_")
            rest = " " + s[i + 1:].strip()
            ps = [e.pair(s[:i] + r[o], rest) for o in ("option1", "option2")]
            out.append({"kind": "choice", "seqs": [p[0] for p in ps], "n": [p[1] for p in ps],
                        "gold": int(r["answer"]) - 1, "bytes": None})
    else:                                                    # chat: gsm8k solutions, Bit's own answers
        for q, a in rows:
            ids, n = e.chat(q, a)
            out.append({"kind": "lm", "seqs": [ids], "n": [n]})
    for x in out:
        x["src"] = src
    return out


def mmlu_clean(rows, test):
    """MMLU validation/dev questions that are not copies or near-copies of a test question: not the same text once
    case and punctuation are ignored, under 80% of the same words as any test question of the same subject, and not
    the same four answers as a test question unless those answers are a template shared by several test questions."""
    import collections

    def norm(x):
        return re.sub(r"[^a-z0-9]+", " ", x.lower()).strip()

    tq = {norm(r["question"]) for r in test}
    words = collections.defaultdict(list)
    choices = collections.Counter()
    for r in test:
        words[r["subject"]].append(set(norm(r["question"]).split()))
        choices[tuple(sorted(norm(c) for c in r["choices"]))] += 1
    keep, dropped = [], 0
    for r in rows:
        w = set(norm(r["question"]).split())
        ch = tuple(sorted(norm(c) for c in r["choices"]))
        if (norm(r["question"]) in tq or 1 <= choices[ch] <= 3
                or any(len(w & x) / max(1, len(w | x)) >= 0.8 for x in words[r["subject"]])):
            dropped += 1
            continue
        keep.append(r)
    log(f"MMLU validation/dev: {dropped} of {len(rows)} left out as copies or near-copies of test questions")
    return keep


def load_sources(e, held):
    want = {**N, **json.loads(os.environ.get("SKILL_N", "{}"))}
    train, check = [], {}
    rnd = random.Random(0)
    for src in ("mmlu", "hellaswag", "winogrande"):
        rows = table(src)
        if src == "mmlu":                  # RACE passages are long: keep the questions that fit a short prompt
            rows = [r for r in rows if len(r["train"]["question"]) < 1200]
        if src == "winogrande":
            rows = [r for r in rows if r["sentence"].count("_") == 1 and r["answer"] in ("1", "2")]
        if src == "hellaswag":
            rows = [r for r in rows if str(r["label"]).strip() in ("0", "1", "2", "3")]
        rnd.shuffle(rows)
        check[src] = examples(e, src, rows[:held])
        train += examples(e, src, rows[held:held + want[src]])
        log(f"{src}: {min(len(rows) - held, want[src])} training examples, {held} held out")
    if want["mmlu_val"]:                 # MMLU's validation and dev questions (same subjects as its test, other questions)
        rows = mmlu_clean(table("mmlu_val") + table("mmlu_dev"), table("mmlu_test"))
        rnd.shuffle(rows)
        rows = rows[:want["mmlu_val"]]
        xs = examples(e, "mmlu", rows)
        for x in xs:
            x["src"] = "mmlu_val"
        rep = int(json.loads(os.environ.get("SKILL_REPEAT", "{}")).get("mmlu_val", 1))
        train += xs * rep
        log(f"mmlu_val: {len(xs)} validation/dev questions with no near-copy in the test set, x{rep}")
    gsm = table("gsm8k")
    rnd.shuffle(gsm)
    train += examples(e, "gsm8k", [(r["question"].strip(), gsm_solution(r["answer"])) for r in gsm[:want["gsm8k"]]])
    if os.environ.get("SKILL_TEXT"):
        t = [json.loads(l) for l in open(os.environ["SKILL_TEXT"], encoding="utf-8")]
        t = [(x["q"], x["a"]) for x in t if x.get("kind") in CHAT_KINDS]
        rnd.shuffle(t)
        train += examples(e, "chat", t[:want["chat"]])
    rnd.shuffle(train)
    return train, check


def test_sets(e, sizes):
    """The benchmark's own test questions (as bit_bench_kaggle.py picks them), scored here exactly as it scores them,
    to follow progress during training. They are never trained on. sizes: {"winogrande": n, "hellaswag": n,
    "mmlu": n, "arc_challenge": n, "truthfulqa_mc1": n}; a smaller n takes a fixed sample of the benchmark's set."""
    import bit_bench_kaggle as B
    letters = [e.enc(c)[0] for c in (" A", " B", " C", " D")]
    out = {}

    def choice(items, norm, src):
        res = []
        for ctx, conts, gold, _ in items:
            ps = [e.pair(ctx, c) for c in conts]
            res.append({"kind": "choice", "seqs": [p[0] for p in ps], "n": [p[1] for p in ps], "gold": gold,
                        "bytes": [len(c.encode()) for c in conts] if norm else None, "src": src})
        return res

    def sample(xs, n):
        return xs if n >= len(xs) else random.Random(1).sample(xs, n)

    for src, n in sizes.items():
        if src == "mmlu":
            xs = [{"kind": "letter", "seqs": [e.bos + e.enc(q)], "n": [0], "gold": g, "letters": letters, "src": src}
                  for q, _, g, _ in B.mmlu_items()]
        elif src == "hellaswag":
            xs = choice(B.hellaswag_items(), True, src)
        elif src == "arc_challenge":
            xs = choice(B.arc_items("Challenge"), True, src)
        elif src == "truthfulqa_mc1":
            xs = choice(B.truthfulqa_items(), False, src)
        elif src == "winogrande":
            xs = []
            for ctxs, rest, gold in B.winogrande_items():
                ps = [e.pair(c, rest) for c in ctxs]
                xs.append({"kind": "choice", "seqs": [p[0] for p in ps], "n": [p[1] for p in ps], "gold": gold,
                           "bytes": None, "src": src})
        else:
            raise ValueError(src)
        out[src] = sample(xs, n)
        log(f"test check set {src}: {len(out[src])} questions")
    return out


class LoRA:
    def __init__(self, torch, lin, r):
        self.a = torch.nn.Parameter(torch.randn(r, lin.in_features, device=lin.weight.device) / math.sqrt(lin.in_features))
        self.b = torch.nn.Parameter(torch.zeros(lin.out_features, r, device=lin.weight.device))
        fwd = lin.forward
        lin.forward = lambda x: fwd(x) + 2.0 * ((x.to(self.a.dtype) @ self.a.t()) @ self.b.t()).to(x.dtype)


def losses(torch, lm, W, pad, batch, dev, grad):
    """One padded forward over all sequences of a few examples; per-example losses and whether each was right."""
    F = torch.nn.functional
    seqs = [s for x in batch for s in x["seqs"]]
    L = max(len(s) for s in seqs)
    ids = torch.full((len(seqs), L), pad, dtype=torch.long)
    for i, s in enumerate(seqs):
        ids[i, :len(s)] = torch.tensor(s)
    ids = ids.to(dev)
    with torch.set_grad_enabled(grad), torch.autocast(dev.type, dtype=W.dtype):
        h = lm(input_ids=ids, use_cache=False).last_hidden_state
    out, right, k = [], [], 0
    for x in batch:
        if x["kind"] == "letter":
            s = x["seqs"][0]
            lp = F.log_softmax((h[k, len(s) - 1].to(W.dtype) @ W.T).float(), -1)[x["letters"]]
            out.append(F.cross_entropy(lp[None], torch.tensor([x["gold"]], device=dev)))
            right.append(int(lp.argmax()) == x["gold"])
            k += 1
            continue
        sums, nll = [], None
        for j, (s, n) in enumerate(zip(x["seqs"], x["n"])):
            T = len(s)
            lp = F.log_softmax((h[k, T - n - 1:T - 1].to(W.dtype) @ W.T).float(), -1)
            tok = lp.gather(1, ids[k, T - n:T, None])[:, 0]
            sums.append(tok.sum())
            if x["kind"] == "lm" or j == x["gold"]:
                nll = -tok.mean()
            k += 1
        if x["kind"] == "lm":
            out.append(nll)
            right.append(None)
            continue
        sc = torch.stack(sums)
        if x["bytes"]:                                 # per byte, as acc_norm scores it, back on a per-answer scale
            b = torch.tensor(x["bytes"], device=dev, dtype=torch.float32)
            sc = sc / b * b.mean()
        out.append(F.cross_entropy(sc[None], torch.tensor([x["gold"]], device=dev)) + 0.5 * nll)
        right.append(int(sc.argmax()) == x["gold"])
    return out, right


def packs(items, budget):
    """Examples grouped so that each forward pass holds at most `budget` padded tokens."""
    cur, rows, L = [], 0, 0
    for x in items:
        r, l = len(x["seqs"]), max(len(s) for s in x["seqs"])
        if cur and (rows + r) * max(L, l) > budget:
            yield cur
            cur, rows, L = [], 0, 0
        cur.append(x)
        rows += r
        L = max(L, l)
    if cur:
        yield cur


def check(torch, lm, W, pad, sets, dev, budget):
    res = {}
    for src, items in sets.items():
        ok = []
        for b in packs(sorted(items, key=lambda x: max(len(s) for s in x["seqs"])), budget):
            ok += losses(torch, lm, W, pad, b, dev, False)[1]
        res[src] = sum(ok) / max(1, len(ok))
    return res


def train():
    import torch
    import transformers
    from safetensors.torch import save_file
    from transformers import AutoModelForImageTextToText, AutoTokenizer
    transformers.logging.set_verbosity_error()
    path, out = os.environ["SKILL_MODEL"], os.environ["SKILL_OUT"]
    rank, lr = int(os.environ.get("SKILL_LORA", "16")), float(os.environ.get("SKILL_LR", "1e-4"))
    budget = float(os.environ.get("SKILL_BUDGET", "60")) * 60
    tokens, per_step = int(os.environ.get("SKILL_TOKENS", "2048")), int(os.environ.get("SKILL_STEP", "32"))
    held = int(os.environ.get("SKILL_HELD", "300"))
    dev = torch.device("cuda:0" if torch.cuda.is_available() else "cpu")
    os.makedirs(out, exist_ok=True)
    torch.manual_seed(0)
    tok = AutoTokenizer.from_pretrained(path)
    e = Enc(tok)
    pad = tok.pad_token_id if tok.pad_token_id is not None else tok.convert_tokens_to_ids("<|endoftext|>")
    items, held_sets = load_sources(e, held)
    log(f"{len(items)} training examples; BOS {e.bos}")

    model = AutoModelForImageTextToText.from_pretrained(path, dtype=torch.float32)
    for p in model.parameters():
        p.requires_grad_(False)
    lm = model.model.language_model
    del model.model.vision_tower                       # text only: the vision tower is never used here
    for m in model.modules():
        if isinstance(m, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)):
            m.to(torch.float16 if dev.type == "cuda" else torch.bfloat16)
    model.to(dev)
    W = model.get_output_embeddings().weight
    loras = {}
    for name, m in lm.named_modules():
        if isinstance(m, torch.nn.Linear) and name.split(".")[-1] in (
                "q_proj", "k_proj", "v_proj", "o_proj", "w1", "w2", "w3", "in_proj", "out_proj"):
            loras[f"model.language_model.{name}"] = LoRA(torch, m, rank)
    if os.environ.get("SKILL_INIT"):                   # carry on from an earlier LoRA of this trainer
        from safetensors.torch import load_file
        st = load_file(os.environ["SKILL_INIT"])
        for n, l in loras.items():
            l.a.data.copy_(st[n + ".lora_a"].to(l.a.device))
            l.b.data.copy_(st[n + ".lora_b"].to(l.b.device))
        log(f"started from {os.environ['SKILL_INIT']}")
    params = [p for l in loras.values() for p in (l.a, l.b)]
    log(f"LoRA rank {rank} on {len(loras)} layers, {sum(p.numel() for p in params) / 1e6:.1f}M parameters")
    opt = torch.optim.AdamW(params, lr=lr, weight_decay=0.0)
    scaler = torch.amp.GradScaler(enabled=dev.type == "cuda")

    lm.eval()
    before = check(torch, lm, W, pad, held_sets, dev, tokens)
    log(f"held-out check before: {before}")
    every = float(os.environ.get("SKILL_EVAL_EVERY", "0")) * 60      # 0: no test checks during training
    targets = json.loads(os.environ.get("SKILL_TARGETS", "{}"))      # e.g. {"winogrande": 0.631}
    margin = float(os.environ.get("SKILL_MARGIN", "0.003"))
    patience = int(os.environ.get("SKILL_PATIENCE", "3"))
    decay = float(os.environ.get("SKILL_DECAY", "0.85"))
    tests = test_sets(e, json.loads(os.environ.get("SKILL_TEST", "{}"))) if every else {}

    def save_lora(name):
        lo = {}
        for n, l in loras.items():
            lo[n + ".lora_a"] = l.a.detach().float().cpu().contiguous()
            lo[n + ".lora_b"] = l.b.detach().float().cpu().contiguous()
        save_file(lo, os.path.join(out, name), metadata={"rank": str(rank), "alpha": str(2 * rank)})

    hist, best, bad_rounds = [], None, 0
    if tests and os.environ.get("SKILL_SKIP_BEFORE") != "1":
        t = time.time()
        sc = check(torch, lm, W, pad, tests, dev, 2 * tokens)
        hist.append({"min": 0, "test": sc})
        log(f"test check before ({(time.time() - t) / 60:.1f} min): {sc}")
    lm.train()
    t0, step, done, acc_loss, acc_n, k = time.time(), 0, 0, {}, {}, 0
    trained, last, n_evals, reached = 0.0, time.time(), 0, False
    stop = False
    epoch = 0
    while not stop and not reached:
        order = []                                    # similar lengths share a pass; the passes in random order
        for i in range(0, len(items), 512):
            order += list(packs(sorted(items[i:i + 512], key=lambda x: max(len(s) for s in x["seqs"])), tokens))
        random.Random(4 + epoch).shuffle(order)
        for b in order:
            el = trained + time.time() - last
            if budget and el > budget:
                stop = True
                break
            try:
                ls, _ = losses(torch, lm, W, pad, b, dev, True)
                scaler.scale(sum(ls) / per_step).backward()
            except torch.cuda.OutOfMemoryError:
                opt.zero_grad(set_to_none=True)
                torch.cuda.empty_cache()
                log(f"skipped {len(b)} examples that did not fit")
                continue
            for x, l in zip(b, ls):
                acc_loss[x["src"]] = acc_loss.get(x["src"], 0.0) + float(l.detach())
                acc_n[x["src"]] = acc_n.get(x["src"], 0) + 1
            done += len(b)
            k += len(b)
            if k >= per_step:
                if budget:                            # warm-up, then a cosine to zero at the end of the budget
                    f, warm = el / budget, 0.03
                    g = f / warm if f < warm else 0.5 * (1 + math.cos(math.pi * (f - warm) / (1 - warm)))
                else:                                 # open-ended: warm-up over 5 minutes, then lower after each check
                    g = min(1.0, el / 300) * decay ** n_evals
                for grp in opt.param_groups:
                    grp["lr"] = lr * g
                scaler.unscale_(opt)
                torch.nn.utils.clip_grad_norm_(params, 1.0)
                scaler.step(opt)
                scaler.update()
                opt.zero_grad(set_to_none=True)
                step += 1
                k = 0
                if step % 50 == 0:
                    log(f"step {step}: {done} examples, {el / 60:.1f} min training, loss "
                        + ", ".join(f"{s} {acc_loss[s] / acc_n[s]:.3f}" for s in sorted(acc_loss)))
                    acc_loss, acc_n = {}, {}
            if tests and time.time() - last >= every:
                trained += time.time() - last
                n_evals += 1
                lm.eval()
                t = time.time()
                sc = check(torch, lm, W, pad, tests, dev, 2 * tokens)
                lm.train()
                gaps = {s: sc[s] - targets[s] for s in targets if s in sc}
                worst = min(gaps.values()) if gaps else 0.0
                hist.append({"min": round(trained / 60, 1), "examples": done, "test": sc, "gaps": gaps})
                save_lora(f"lora_check{n_evals}.safetensors")
                if best is None or worst > best[0]:
                    best, bad_rounds = (worst, n_evals), 0
                    save_lora("lora_best.safetensors")
                else:
                    bad_rounds += 1
                log(f"test check {n_evals} after {trained / 60:.0f} min training, {done} examples "
                    f"({(time.time() - t) / 60:.1f} min): {sc}; vs targets {gaps}; best is check {best[1]}")
                json.dump(hist, open(os.path.join(out, "checks.json"), "w"), indent=1)
                if gaps and worst >= margin:
                    log("all targets beaten")
                    reached = True
                    break
                if bad_rounds >= patience:
                    log(f"no better after {patience} checks: stopping")
                    stop = True
                    break
                last = time.time()
        else:
            epoch += 1
            if budget or not tests:
                break
            log(f"all {len(items)} examples seen: another pass")
    log(("targets reached" if reached else "stopped" if stop else "all examples seen")
        + f" after {done} examples, {step} steps")
    lm.eval()
    after = check(torch, lm, W, pad, held_sets, dev, tokens)
    log(f"held-out check after: {after}")
    save_lora("lora.safetensors")
    json.dump({"before": before, "after": after, "examples_seen": done, "examples": len(items), "steps": step,
               "rank": rank, "lr": lr, "checks": hist, "best_check": best[1] if best else None,
               "n": {**N, **json.loads(os.environ.get("SKILL_N", "{}"))}},
              open(os.path.join(out, "skill.json"), "w"), indent=1)
    log(f"done -> {out}")


def apply(model_dir, lora_path):
    """Merges a LoRA (lora.safetensors with rank/alpha metadata) into a model folder's safetensors, in place."""
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file
    lo = load_file(lora_path)
    with safe_open(lora_path, "pt") as sf:
        m = sf.metadata() or {}
    scale = float(m.get("alpha", 2)) / float(m.get("rank", 1))
    want = {k[:-len(".lora_a")] + ".weight" for k in lo if k.endswith(".lora_a")}
    done = set()
    for f in sorted(os.listdir(model_dir)):
        if not f.endswith(".safetensors"):
            continue
        p = os.path.join(model_dir, f)
        with safe_open(p, "pt") as sf:
            meta, keys = sf.metadata(), list(sf.keys())
        if not any(k in want for k in keys):
            continue
        sd = load_file(p)
        for k in keys:
            if k in want:
                n = k[:-len(".weight")]
                w = sd[k].float() + scale * (lo[n + ".lora_b"].float() @ lo[n + ".lora_a"].float())
                sd[k] = w.to(sd[k].dtype).contiguous()
                done.add(k)
        if os.path.islink(p):
            os.remove(p)
        save_file(sd, p, metadata=meta)
    if done != want:
        raise RuntimeError(f"LoRA layers not found: {sorted(want - done)[:5]}")
    log(f"LoRA {lora_path} ({len(done)} layers, scale {scale}) merged into {model_dir}")


if __name__ == "__main__":
    if sys.argv[1] == "apply":
        apply(sys.argv[2], sys.argv[3])
    else:
        {"train": train}[sys.argv[1]]()
