"""Win back a blended vision model's picture skills by retraining its projector (and, optionally, a small LoRA).

Blending Liquid Fusion VL 2B's language model toward LFM3-1.7B wins knowledge but costs pictures (AI2D 81 -> 69 at
0.65): the projector, which turns the vision tower's output into the language model's input, was trained for Liquid
Fusion's language model, not the blend. This retrains it on picture questions (and captions) from The Cauldron with
the language model frozen, so text skills stay exactly as they are. HEAL_LORA > 0 also trains a LoRA on the language
model, which may win back more but can move text scores.

    python3 bit_vision_heal.py prep    downloads and samples the training set once (HEAL_DATA)
    python3 bit_vision_heal.py train   trains, checks AI2D before and after, writes the result

    HEAL_MODEL  the model (HF folder)                      HEAL_OUT   where the healed weights go (folder)
    HEAL_DATA   sampled training set folder (/tmp/heal)    HEAL_N     training examples (7000)
    HEAL_LORA   LoRA rank on the language model (0)        HEAL_DEV   device (cuda:0)
    HEAL_LR     projector learning rate (5e-5)             HEAL_LORA_LR  LoRA learning rate (1e-4)
    HEAL_VAL    AI2D check questions (300)                 HEAL_MAXPX  longest image side (768)
    HEAL_SOURCES  comma list of Cauldron subsets (default: the mix in SOURCES)
    HEAL_THREADS  CPU threads (all)                        HEAL_CKPT  save a resume point every N steps (25)
    HEAL_MAXLEN   longest example in tokens, picture included (2048)
    HEAL_BEFORE   the AI2D check before training, when already known (skips running it)
    HEAL_ROWS     use only the first N picture examples of the training set (all)
    HEAL_TEXT     a JSONL file of text-only {"q", "a", "kind"} examples mixed in (with "prev": the chat's earlier
                  [{"role", "content"}] turns, for multi-turn examples; with "raw": true, plain "Q: ...\nA: ..." text
                  after "ctx", no chat template), so the language model's text skills
                  hold while a LoRA adapts it to pictures; HEAL_TEXT_KINDS picks kinds (chat_en,chat_es,code,maths),
                  HEAL_TEXT_N how many (as many as there are picture examples)
    HEAL_BUDGET   minutes of training at most; then it stops early and saves (no limit)
    HEAL_LR=0     leaves the projector as it is (train the LoRA only)
    HEAL_FULL_LAYERS  whole language-model layers to train, e.g. "15-18" (bit_upscale.py's new layers), in fp32
                  with Adafactor at HEAL_FULL_LR (1e-4); saved to layers.safetensors. HEAL_GC=1 recomputes
                  activations in the backward pass to save RAM
    HEAL_ANSLEN   longest answer trained on, in tokens (384)
    HEAL_THINK_AUTO=1  prompts end right after "<|im_start|>assistant\n" (the auto-thinking template with thinking
                  on), and the answers carry their own think block (bit_think_data.py makes such examples);
                  picture rows, and text rows with "off": true, are still asked with thinking off

On a GPU the frozen weights run in fp16; on a CPU in bf16 (fast on CPUs with AMX). A stopped run picks up from its
last resume point (HEAL_OUT/ckpt.pt) when started again with the same settings.

The AI2D check uses the second half of the AI2D test set, which the benchmark (first half) never sees; AI2D's own
training set is left out of the mix so the benchmark's AI2D score stays a fair test.

The output folder holds projector.safetensors (the new projector) and, with a LoRA, lora.safetensors in the format
bit1b_kaggle.merge() applies, plus heal.json with the before/after scores.
"""
import io
import json
import math
import os
import random
import re
import sys
import time

DATA = os.environ.get("HEAL_DATA", "/tmp/heal")
# Cauldron subset -> examples taken (scaled to HEAL_N). Diagrams and science first, then charts, documents, photos.
SOURCES = {"tqa": 1500, "scienceqa": 1400, "iconqa": 800, "diagram_image_to_text": 300, "chartqa": 700,
           "docvqa": 500, "aokvqa": 800, "vqav2": 600, "textcaps": 400}
AI2D_VAL = ("lmms-lab/ai2d", "data/test-00001-of-00002.parquet")


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def tidy(a):
    """'Answer: B' -> 'B'. The Cauldron prefixes multiple-choice answers; training on that teaches the model to open
    with 'Answer:' instead of the letter, which cost 24 points on the AI2D check (letter scored first)."""
    m = re.fullmatch(r"Answer:\s*([A-Z])\.?", a.strip())
    return m.group(1) if m else a


def shrink(b, maxpx):
    from PIL import Image
    img = Image.open(io.BytesIO(b)).convert("RGB")
    if max(img.size) > maxpx:
        img.thumbnail((maxpx, maxpx))
    out = io.BytesIO()
    img.save(out, "JPEG", quality=90)
    return out.getvalue()


def prep():
    import pyarrow.parquet as pq
    from huggingface_hub import HfApi, hf_hub_download
    n_total = int(os.environ.get("HEAL_N", "7000"))
    maxpx = int(os.environ.get("HEAL_MAXPX", "768"))
    want = os.environ.get("HEAL_SOURCES")
    src = {k: v for k, v in SOURCES.items() if not want or k in want.split(",")}
    scale = n_total / sum(src.values())
    files = [f.path for f in HfApi().list_repo_tree("HuggingFaceM4/the_cauldron", repo_type="dataset", recursive=True)
             if f.path.endswith(".parquet")]
    rows = []
    for name, n in src.items():
        n = max(1, round(n * scale))
        first = sorted(p for p in files if p.startswith(name + "/"))[0]      # one shard is plenty
        p = hf_hub_download("HuggingFaceM4/the_cauldron", first, repo_type="dataset", cache_dir=os.path.join(DATA, "dl"))
        t = pq.read_table(p, columns=["images", "texts"])
        idx = random.Random(0).sample(range(t.num_rows), min(n, t.num_rows))
        got = 0
        for r in t.take(idx).to_pylist():
            if not r["images"] or not r["texts"]:
                continue
            turn = random.Random(len(rows)).choice(r["texts"])
            q, a = (turn.get("user") or "").strip(), (turn.get("assistant") or "").strip()
            if not q or not a or len(a) > 1200:
                continue
            rows.append({"src": name, "q": q, "a": a, "img": shrink(r["images"][0]["bytes"], maxpx)})
            got += 1
        log(f"{name}: {got} examples from {first}")
        del t
        os.remove(p)
    random.Random(1).shuffle(rows)
    import pickle
    pickle.dump(rows, open(os.path.join(DATA, "train.pkl"), "wb"))
    log(f"{len(rows)} training examples -> {DATA}/train.pkl")


class LoRA:
    """A LoRA on a frozen nn.Linear: y = W x + (alpha / r) * B A x."""

    def __init__(self, torch, lin, r):
        self.lin, self.scale = lin, 2.0
        self.a = torch.nn.Parameter(torch.randn(r, lin.in_features, device=lin.weight.device) / math.sqrt(lin.in_features))
        self.b = torch.nn.Parameter(torch.zeros(lin.out_features, r, device=lin.weight.device))
        fwd = lin.forward
        lin.forward = lambda x: fwd(x) + self.scale * ((x.to(self.a.dtype) @ self.a.t()) @ self.b.t()).to(x.dtype)


def half_type(torch, dev):
    return torch.float16 if dev.type == "cuda" else torch.bfloat16


def ai2d_check(torch, model, proc, tok, dev, rows):
    letters = [tok(c, add_special_tokens=False)["input_ids"][0] for c in "ABCD"]
    from PIL import Image
    right = 0
    model.eval()
    for r in rows:
        opts = r["options"][:4]
        text = (r["question"] + "\n" + "".join(f"{'ABCD'[i]}. {o}\n" for i, o in enumerate(opts))
                + "Answer with the option's letter from the given choices directly.")
        img = Image.open(io.BytesIO(r["image"]["bytes"])).convert("RGB")
        for attempt in range(2):
            if attempt:
                torch.cuda.empty_cache()
                img.thumbnail((768, 768))
            msgs = [{"role": "user", "content": [{"type": "image", "image": img}, {"type": "text", "text": text}]}]
            inp = proc.apply_chat_template(msgs, add_generation_prompt=True, tokenize=True, return_dict=True,
                                           return_tensors="pt", enable_thinking=False)
            inp = {k: v.to(dev) for k, v in inp.items()}
            try:
                with torch.no_grad(), torch.autocast(dev.type, dtype=half_type(torch, dev)):
                    logits = model(**inp, logits_to_keep=1).logits[0, -1].float()
                break
            except torch.cuda.OutOfMemoryError:
                if attempt:
                    raise
        sc = [float(logits[t]) for t in letters[:len(opts)]]
        right += max(range(len(opts)), key=lambda i: sc[i]) == int(r["answer"])
    return right / max(1, len(rows))


def train():
    import pickle
    import torch
    import transformers
    from huggingface_hub import hf_hub_download
    from safetensors.torch import save_file
    from transformers import AutoModelForImageTextToText, AutoTokenizer
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from bit_bench_kaggle import native_processor
    transformers.logging.set_verbosity_error()
    path, out = os.environ["HEAL_MODEL"], os.environ["HEAL_OUT"]
    rank = int(os.environ.get("HEAL_LORA", "0"))
    dev = torch.device(os.environ.get("HEAL_DEV", "cuda:0" if torch.cuda.is_available() else "cpu"))
    lr, lora_lr = float(os.environ.get("HEAL_LR", "5e-5")), float(os.environ.get("HEAL_LORA_LR", "1e-4"))
    n_val = int(os.environ.get("HEAL_VAL", "300"))
    accum = int(os.environ.get("HEAL_ACCUM", "8"))
    every = int(os.environ.get("HEAL_CKPT", "25"))
    maxlen = int(os.environ.get("HEAL_MAXLEN", "2048"))
    if os.environ.get("HEAL_THREADS"):
        torch.set_num_threads(int(os.environ["HEAL_THREADS"]))
    os.makedirs(out, exist_ok=True)
    torch.manual_seed(0)

    tok = AutoTokenizer.from_pretrained(path)
    proc = native_processor(path)
    model = AutoModelForImageTextToText.from_pretrained(path, dtype=torch.float32)
    proj = model.model.multi_modal_projector
    for p in model.parameters():
        p.requires_grad_(False)
    keep = set(id(m) for m in proj.modules())  # frozen weights in fp16 (GPU) or bf16 (CPU), the projector in fp32
    for m in model.modules():
        if isinstance(m, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)) and id(m) not in keep:
            m.to(half_type(torch, dev))
    model.to(dev)
    for p in proj.parameters():
        p.requires_grad_(lr > 0)
    full = {}                                        # whole layers trained (bit_upscale.py's new layers), in fp32
    for part in filter(None, os.environ.get("HEAL_FULL_LAYERS", "").split(",")):
        a, _, b = part.partition("-")
        for i in range(int(a), int(b or a) + 1):
            layer = model.model.language_model.layers[i]
            layer.to(torch.float32)
            for n, p in layer.named_parameters():
                p.requires_grad_(True)
                full[f"model.language_model.layers.{i}.{n}"] = p
    if os.environ.get("HEAL_GC") == "1":            # recompute activations in the backward pass: less RAM
        model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    loras = {}
    if rank:
        lm = model.model.language_model
        for name, m in lm.named_modules():
            if isinstance(m, torch.nn.Linear) and name.split(".")[-1] in (
                    "q_proj", "k_proj", "v_proj", "o_proj", "w1", "w2", "w3", "in_proj", "out_proj"):
                loras[f"model.language_model.{name}"] = LoRA(torch, m, rank)
    params = [{"params": list(proj.parameters()), "lr": lr}] if lr > 0 else []
    if loras:
        params.append({"params": [p for l in loras.values() for p in (l.a, l.b)], "lr": lora_lr})
    if full:
        params.append({"params": list(full.values()), "lr": float(os.environ.get("HEAL_FULL_LR", "1e-4"))})
        from transformers.optimization import Adafactor  # factored second moments: little RAM for ~250M weights
        opt = Adafactor(params, lr=params[0]["lr"], scale_parameter=False, relative_step=False, warmup_init=False,
                        weight_decay=0.0)
    else:
        opt = torch.optim.AdamW(params, weight_decay=0.0)
    base_lrs = [g["lr"] for g in opt.param_groups]
    scaler = torch.amp.GradScaler(enabled=dev.type == "cuda")

    import pyarrow.parquet as pq
    vt = pq.read_table(hf_hub_download(AI2D_VAL[0], AI2D_VAL[1], repo_type="dataset")).to_pylist()
    val = random.Random(0).sample(vt, min(n_val, len(vt)))
    ckpt, start = os.path.join(out, "ckpt.pt"), 0
    if os.path.isfile(ckpt):
        c = torch.load(ckpt, weights_only=False)
        proj.load_state_dict(c["proj"])
        for n, (a, b) in c["lora"].items():
            loras[n].a.data.copy_(a)
            loras[n].b.data.copy_(b)
        for n, v in c.get("full", {}).items():
            full[n].data.copy_(v)
        opt.load_state_dict(c["opt"])
        start, before, hist = c["rows"], c["before"], c["hist"]
        log(f"resuming after {start} examples (step {start // accum})")
    elif os.environ.get("HEAL_BEFORE"):              # the check before training, already known for this model
        before, start = float(os.environ["HEAL_BEFORE"]), 0
        hist = [{"step": 0, "ai2d": before}]
    else:
        before = ai2d_check(torch, model, proc, tok, dev, val)
        log(f"AI2D check before: {before:.3f} on {len(val)}")
        hist = [{"step": 0, "ai2d": before}]

    rows = pickle.load(open(os.path.join(DATA, "train.pkl"), "rb"))
    if os.environ.get("HEAL_ROWS"):
        rows = rows[:int(os.environ["HEAL_ROWS"])]
    if os.environ.get("HEAL_TEXT"):                  # text-only examples mixed in evenly
        kinds = set(os.environ.get("HEAL_TEXT_KINDS", "chat_en,chat_es,code,maths").split(","))
        txt = [json.loads(l) for l in open(os.environ["HEAL_TEXT"], encoding="utf-8")]
        txt = [{"src": t["kind"], "q": t["q"], "a": t["a"], "img": None, "off": bool(t.get("off")), "prev": t.get("prev"),
                "raw": t.get("raw"), "ctx": t.get("ctx", "")} for t in txt if t.get("kind") in kinds]
        random.Random(2).shuffle(txt)
        txt = txt[:int(os.environ.get("HEAL_TEXT_N", len(rows)))]
        mixed = rows + txt
        random.Random(3).shuffle(mixed)
        log(f"{len(rows)} picture + {len(txt)} text examples")
        rows = mixed
    budget = float(os.environ.get("HEAL_BUDGET", "0")) * 60
    anslen = int(os.environ.get("HEAL_ANSLEN", "384"))
    think_auto = os.environ.get("HEAL_THINK_AUTO") == "1"
    end = tok("<|im_end|>", add_special_tokens=False)["input_ids"]
    from PIL import Image
    steps = len(rows) // accum
    warm = max(1, steps // 20)
    model.train()
    t0, run, seen = time.time(), 0.0, 0
    for i, r in enumerate(rows):
        if i < start:
            continue
        if budget and time.time() - t0 > budget:
            log(f"time budget reached after {i} examples (step {i // accum} of {steps})")
            break
        if r.get("raw"):                             # plain "Q: ... A: ..." text, no chat template
            prompt = ([tok.bos_token_id] if tok.bos_token_id is not None else []) + \
                tok(r["ctx"] + "Q: " + r["q"] + "\nA:", add_special_tokens=False)["input_ids"]
            ans = (tok(" " + r["a"], add_special_tokens=False)["input_ids"] +
                   tok("\n\n", add_special_tokens=False)["input_ids"])[:anslen]
            ids = torch.tensor([prompt + ans])
            inp = {"input_ids": ids, "attention_mask": torch.ones_like(ids)}
        elif r["img"] is None:
            msgs = [{"role": "user", "content": [{"type": "text", "text": r["q"]}]}]
            if r.get("prev"):                        # earlier turns of the chat; only the last reply is trained on
                msgs = [{"role": m["role"], "content": [{"type": "text", "text": m["content"]}]}
                        for m in r["prev"]] + msgs
        else:
            img = Image.open(io.BytesIO(r["img"])).convert("RGB")
            msgs = [{"role": "user", "content": [{"type": "image", "image": img}, {"type": "text", "text": r["q"]}]}]
        # auto template: pictures and rows marked "off" are asked with thinking off (an empty think block in the
        # prompt), the way the app and the benchmark ask them; the rest leave the model to choose
        if not r.get("raw"):
            off = r.get("off", r["img"] is not None)
            inp = proc.apply_chat_template(msgs, add_generation_prompt=True, tokenize=True, return_dict=True,
                                           return_tensors="pt", enable_thinking=think_auto and not off)
            ans = tok(tidy(r["a"]), add_special_tokens=False)["input_ids"][:anslen] + end
            ids = torch.cat([inp["input_ids"], torch.tensor([ans])], 1)
            inp["input_ids"], inp["attention_mask"] = ids, torch.ones_like(ids)
        inp = {k: v.to(dev) for k, v in inp.items()}
        try:
            if ids.shape[1] > maxlen:
                log(f"skipped an example of {ids.shape[1]} tokens")
                continue
            with torch.autocast(dev.type, dtype=half_type(torch, dev)):  # logits for the answer only, not the picture
                logits = model(**inp, logits_to_keep=len(ans) + 1).logits[0, :-1].float()
            loss = torch.nn.functional.cross_entropy(logits, torch.tensor(ans, device=dev)) / accum
            scaler.scale(loss).backward()
        except torch.cuda.OutOfMemoryError:
            opt.zero_grad(set_to_none=True)
            torch.cuda.empty_cache()
            log(f"skipped an example that did not fit ({ids.shape[1]} tokens)")
            continue
        run += loss.item() * accum
        seen += 1
        if (i + 1) % accum == 0:
            step = (i + 1) // accum
            f = step / warm if step < warm else 0.5 * (1 + math.cos(math.pi * (step - warm) / max(1, steps - warm)))
            for g, b in zip(opt.param_groups, base_lrs):
                g["lr"] = b * f
            scaler.unscale_(opt)
            torch.nn.utils.clip_grad_norm_([p for g in params for p in g["params"]], 1.0)
            scaler.step(opt)
            scaler.update()
            opt.zero_grad(set_to_none=True)
            if step % 50 == 0:
                import resource
                rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 2 ** 20
                log(f"step {step}/{steps} loss {run / max(1, seen):.3f} ({(time.time() - t0) / 60:.1f} min, "
                    f"peak RAM {rss:.1f} GB)")
                run = seen = 0
            if step % max(1, steps // 4) == 0 or step in (50, steps):     # step 50: catch a bad run early
                acc = ai2d_check(torch, model, proc, tok, dev, val[:150] if step != steps else val)
                hist.append({"step": step, "ai2d": acc, "n": 150 if step != steps else len(val)})
                log(f"AI2D check at step {step}: {acc:.3f}")
                model.train()
            if step % every == 0 and step != steps:
                torch.save({"proj": proj.state_dict(), "opt": opt.state_dict(), "rows": i + 1, "before": before,
                            "hist": hist, "lora": {n: (l.a.detach(), l.b.detach()) for n, l in loras.items()},
                            "full": {n: p.detach() for n, p in full.items()}},
                           ckpt + ".tmp")
                os.replace(ckpt + ".tmp", ckpt)
    if hist[-1]["step"] == 0 or hist[-1].get("n") != len(val):   # stopped early by the budget: the full check now
        acc = ai2d_check(torch, model, proc, tok, dev, val)
        hist.append({"step": i // accum, "ai2d": acc, "n": len(val)})
        log(f"AI2D check at the end: {acc:.3f}")
    after = hist[-1]["ai2d"]
    sd = {f"model.multi_modal_projector.{k}": v.detach().float().cpu().contiguous() for k, v in proj.state_dict().items()}
    save_file(sd, os.path.join(out, "projector.safetensors"))
    if loras:
        lo = {}
        for n, l in loras.items():
            lo[n + ".lora_a"] = l.a.detach().float().cpu().contiguous()
            lo[n + ".lora_b"] = l.b.detach().float().cpu().contiguous()
        save_file(lo, os.path.join(out, "lora.safetensors"), metadata={"rank": str(rank), "alpha": str(2 * rank)})
    if full:
        save_file({n: p.detach().float().cpu().contiguous() for n, p in full.items()}, os.path.join(out, "layers.safetensors"))
    json.dump({"before": before, "after": after, "history": hist, "rank": rank, "lr": lr, "lora_lr": lora_lr,
               "examples": len(rows), "val": len(val)}, open(os.path.join(out, "heal.json"), "w"), indent=1)
    if os.path.isfile(ckpt):
        os.remove(ckpt)
    log(f"AI2D check: {before:.3f} -> {after:.3f}; weights in {out}")


def apply(model_dir, heal_dir):
    """Writes the healed projector into a model folder's safetensors in place."""
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file
    new = load_file(os.path.join(heal_dir, "projector.safetensors"))
    hit = set()
    for f in sorted(os.listdir(model_dir)):
        if not f.endswith(".safetensors"):
            continue
        p = os.path.join(model_dir, f)
        with safe_open(p, "pt") as sf:
            meta, keys = sf.metadata(), list(sf.keys())
        if not any(k in new for k in keys):
            continue
        sd = load_file(p)
        for k in keys:
            if k in new:
                sd[k] = new[k].to(sd[k].dtype).contiguous()
                hit.add(k)
        save_file(sd, p, metadata=meta)
    if hit != set(new):
        raise RuntimeError(f"projector tensors not found: {sorted(set(new) - hit)}")
    log(f"healed projector ({len(hit)} tensors) written into {model_dir}")
    lp = os.path.join(heal_dir, "lora.safetensors")
    if not os.path.isfile(lp):
        return
    lo = load_file(lp)
    with safe_open(lp, "pt") as sf:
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
        save_file(sd, p, metadata=meta)
    if done != want:
        raise RuntimeError(f"LoRA layers not found: {sorted(want - done)[:5]}")
    log(f"LoRA ({len(done)} layers, scale {scale}) merged into {model_dir}")


if __name__ == "__main__":
    {"prep": prep, "train": train}[sys.argv[1]]() if sys.argv[1] != "apply" else apply(sys.argv[2], sys.argv[3])
