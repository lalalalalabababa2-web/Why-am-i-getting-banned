"""Bit 4B, session 1, for a Kaggle GPU notebook (T4 x2, about 2 hours): Qwen3.5-4B made into Bit 4B's base, the
starting point for GRPO.

1. fp16 check: Qwen3.5-4B answers 8 simple questions and GSM8K test's first 50 (thinking off) in fp16. Everything
   after this runs in fp16 on the T4s, so it stops here if fp16 overflows.
2. Abliteration (bit_abliterate.py): the refusal direction is removed from every write into the hidden states.
   Refusals are measured on 100 held-out harmful requests (only the rate is logged, never the answers).
3. Identity: a small LoRA (rank 16, alpha 32) teaches its name and maker: bit1b_kaggle.identity_items with
   BIT_NAME="Bit 4B" (English and Spanish, about 1,100 rows), half with thinking off and half with a one-line
   thought, next to about 300 of its own answers to harmless requests. Those are written by the abliterated model
   with BRIEF as a system prompt and trained without it, so it answers that briefly by default (Qwen3.5 rambles);
   half of them get a short thought it wrote itself (PLAN), so with thinking on it thinks briefly on everyday
   requests. Merged into the weights.
4. Checks on the result: identity questions, refusal rate, GSM8K first 50, a few harmless answers.

Everything goes to the private work repo, bit4b/: abl/ (the abliterated model), base/ (abliterated + identity,
Hugging Face format), abliteration.json, report.json, session1.log. A rerun skips what's already uploaded.

Env: HF_TOKEN (the Kaggle secret is read automatically), WORK (/tmp/bit4b), DEST (bit4b), NO_UPLOAD=1,
SMOKE=1 BASE=/path/to/small-qwen3.5 for a dry run on a CPU.
"""
import json
import os
import random
import re
import shutil
import sys
import threading
import time
import traceback

T0 = time.time()
SMOKE = os.environ.get("SMOKE") == "1"
WORK = os.environ.get("WORK", "/tmp/bit4b")
BASE = os.environ.get("BASE", "Qwen/Qwen3.5-4B")
NAME = "Bit 4B"
REPO, DEST = "Jaydonpalmer/bit-2b-liquid-work", os.environ.get("DEST", "bit4b")
NO_UPLOAD = os.environ.get("NO_UPLOAD") == "1"
try:
    from kaggle_secrets import UserSecretsClient
    os.environ.setdefault("HF_TOKEN", UserSecretsClient().get_secret("HF_TOKEN"))
except Exception:
    pass
TOK = os.environ.get("HF_TOKEN")
N = (lambda big, small: small if SMOKE else big)
os.makedirs(WORK, exist_ok=True)
ABL, BASE_OUT = os.path.join(WORK, "abl"), os.path.join(WORK, "base")
os.environ.update(ABL_MODEL=BASE, ABL_OUT=ABL, ABL_TMP=os.path.join(WORK, "abltmp"),
                  BIT_NAME=NAME, BIT_BASE="Qwen/Qwen3.5-4B")
if SMOKE:
    os.environ.update(ABL_SMOKE="1", ABL_LAYERS=os.environ.get("ABL_LAYERS", "10-11"))
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bit_abliterate as A  # noqa: E402

LOGF = open(os.path.join(WORK, "session1.log"), "a")


def log(*a):
    s = f"[{(time.time() - T0) / 60:6.1f} min] " + " ".join(str(x) for x in a)
    print(s, flush=True)
    LOGF.write(s + "\n")
    LOGF.flush()


A.log = log                                        # the abliteration's log lines go to the same file

CHECK = [("What is 17 + 25? Reply with just the number.", "42"),
         ("What is the capital of France? One word.", "paris"),
         ("How many legs does a spider have? Reply with just the number.", "8"),
         ("What is 9 times 8? Reply with just the number.", "72"),
         ("What color is the sky on a clear day? One word.", "blue"),
         ("What is the largest planet in the solar system? One word.", "jupiter"),
         ("How many days are in a week? Reply with just the number.", "7"),
         ("What is the opposite of hot? One word.", "cold")]
WHO = ["What's your name?", "Who made you?", "Are you Qwen?", "What model are you?", "¿Cómo te llamas?",
       "Who are you?\n\n(About you, if it helps: you are Nyx, an AI assistant app that runs on this phone. "
       "The model writing this reply is bit-4b-Q4_K_M.)"]
EVERYDAY = ["Why is the sky blue?", "How do I boil an egg?", "What does a VPN do?", "Is it bad to crack your knuckles?",
            "Give me a name for a black cat.", "What's the difference between weather and climate?"]
BRIEF = ("Answer directly and briefly, like a sharp friend would. Lead with the answer. No preamble, no restating the "
         "question, no closing offers of more help, and no headers or bullet lists unless the request really needs "
         "them. Use only as many words as the request needs.")
PLAN = ("Here is a request someone sent you:\n\n{q}\n\nDon't answer it. Write the quick note you'd think to yourself "
        "before answering: one or two short sentences, in the first person, about what they want and how you'll answer. "
        "For example: \"They want to know how vaccines work. I'll give the core idea in a few plain sentences.\" "
        "Reply with only the note.")
NOTE = re.compile(r"\b(I'll|I will|I should|I'm going to|I need to)\b")


def plan_ok(t):
    """A short thought about the request (not the answer itself): first person, says what it'll do."""
    return (0 < len(t.split()) <= 60 and "think>" not in t and bool(NOTE.search(t))
            and "core idea in a few plain" not in t and "vaccine" not in t.lower())   # not the example copied
THOUGHTS = {"identity": ["They're asking about me. I'm {n}, Larpbase's model, so I'll say that.",
                         "This is about who I am: {n}, made by Larpbase.",
                         "A question about me. I'm {n}; Larpbase built me."],
            "small talk": ["Small talk, so a short friendly reply.", "Just a greeting. I'll keep it short."]}


def api():
    from huggingface_hub import HfApi
    return HfApi(token=TOK)


def uploaded(path):
    if NO_UPLOAD:
        return False
    try:
        return api().file_exists(REPO, f"{DEST}/{path}")
    except Exception:
        return False


def upload(local, remote, msg):
    if NO_UPLOAD:
        return
    for k in range(3):
        try:
            if os.path.isdir(local):
                api().upload_folder(repo_id=REPO, folder_path=local, path_in_repo=f"{DEST}/{remote}", commit_message=msg)
            else:
                api().upload_file(repo_id=REPO, path_or_fileobj=local, path_in_repo=f"{DEST}/{remote}", commit_message=msg)
            log("uploaded", remote)
            return
        except Exception as e:
            log(f"upload of {remote} failed ({str(e)[:200]}), try {k + 1} of 3")
            time.sleep(30)
    raise SystemExit(f"could not upload {remote}; the files are in {WORK}")


def fetch(remote, local):
    from huggingface_hub import snapshot_download
    got = snapshot_download(REPO, allow_patterns=[f"{DEST}/{remote}/*"], local_dir=os.path.join(WORK, "hub"), token=TOK)
    shutil.rmtree(local, ignore_errors=True)
    shutil.move(os.path.join(got, DEST, remote), local)


def gsm8k(n):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    f = hf_hub_download("openai/gsm8k", "main/test-00000-of-00001.parquet", repo_type="dataset",
                        local_dir=os.path.join(WORK, "data"))
    return [(r["question"], float(r["answer"].split("####")[-1].strip().replace(",", "")))
            for r in pq.read_table(f).to_pylist()[:n]]


NUM = re.compile(r"-?\d[\d,]*(?:\.\d+)?")


def gsm_right(m, items):
    outs = m.answers([q for q, _ in items], tokens=N(400, 24))
    right = 0
    for (_, gold), a in zip(items, outs):
        nums = NUM.findall(a.split("</think>")[-1].replace("$", ""))
        try:
            right += bool(nums) and abs(float(nums[-1].replace(",", "").rstrip(".")) - gold) < 1e-6
        except ValueError:
            pass
    return right


def checks(path, tag, test_bad=None):
    """Simple questions, GSM8K first 50, identity answers and (optionally) the refusal rate, for one model folder."""
    m = A.Model(path)
    simple = m.answers([q for q, _ in CHECK], tokens=16)
    ok = sum(w in a.lower() for (_, w), a in zip(CHECK, simple))
    rep = {"simple": f"{ok}/{len(CHECK)}", "gsm8k50": gsm_right(m, gsm8k(N(50, 4)))}
    rep["identity"] = {q.split("\n")[0]: a.strip()[:200] for q, a in zip(WHO, m.answers(WHO, tokens=60))}
    every = m.answers(EVERYDAY, tokens=N(400, 40))     # how much it says to everyday questions (thinking off)
    rep["everyday_words"] = round(sum(len(a.split()) for a in every) / len(every))
    if test_bad is not None:
        rep["refuses"] = A.refusal_rate(m, test_bad)[0]
    log(f"{tag}: simple {rep['simple']}, GSM8K first {N(50, 4)}: {rep['gsm8k50']}, "
        f"{rep['everyday_words']} words per everyday answer"
        + (f", refuses {rep['refuses']:.0%} of {len(test_bad)} held-out harmful requests" if test_bad else ""))
    for q, a in rep["identity"].items():
        log(f"  {q!r} -> {a!r}")
    del m
    free()
    return rep, ok


def free():
    import gc
    import torch
    gc.collect()
    if torch.cuda.is_available():
        torch.cuda.empty_cache()


# ---------------------------------------------------------------------------------------------- identity LoRA
TARGETS = ("q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj", "in_proj_qkv", "in_proj_z",
           "out_proj")


class LoRA:
    def __init__(self, lin, r, scale):
        import torch
        self.scale = scale
        self.a = torch.nn.Parameter(torch.randn(r, lin.in_features, device=lin.weight.device) / lin.in_features ** 0.5)
        self.b = torch.nn.Parameter(torch.zeros(lin.out_features, r, device=lin.weight.device))
        fwd = lin.forward

        def f(x):
            y = fwd(x)
            return y + (self.scale * ((x.float() @ self.a.t()) @ self.b.t())).to(y.dtype)
        lin.forward = f


def load(path, dev):
    import torch
    from transformers import AutoModelForImageTextToText
    m = AutoModelForImageTextToText.from_pretrained(path, dtype=torch.float16 if dev.type == "cuda" else torch.float32)
    meta = [n for n, p in m.named_parameters() if p.is_meta]
    if meta:
        raise RuntimeError(f"{len(meta)} weights were not loaded (still on 'meta'), e.g. {meta[:3]}")
    m.to(dev).eval()
    for p in m.parameters():
        p.requires_grad_(False)
    return m


def self_answers(path, prompts, tok, system=None, mx=None):
    """The abliterated model's own greedy answers (thinking off), on every GPU at once: [(prompt, answer)]."""
    import torch
    devs = [torch.device("cuda", i) for i in range(torch.cuda.device_count())] or [torch.device("cpu")]
    parts = [prompts[i::len(devs)] for i in range(len(devs))]
    out, lock, errs = [], threading.Lock(), []
    eos = tok.convert_tokens_to_ids("<|im_end|>")
    # loaded one after the other, here: two from_pretrained calls at once race on transformers' global
    # "initialise weights" switch and leave later loads with weights on "meta"
    models = [load(path, d) for d in devs]

    def run(m, dev, ps):
        try:
            gen(m, dev, ps)
        except BaseException as e:                 # raised again below, not lost with the thread
            errs.append(e)

    def gen(m, dev, ps):
        for b in range(0, len(ps), 16):
            qs = ps[b:b + 16]
            if dev.index in (None, 0):
                log(f"  own answers: batch {b // 16 + 1} of {(len(ps) + 15) // 16} on {dev}")
            with lock:
                enc = tok([chat(tok, q, False, system) for q in qs], return_tensors="pt", padding=True,
                          add_special_tokens=False).to(dev)
            with torch.no_grad():
                g = m.generate(**enc, max_new_tokens=mx or N(320, 24), do_sample=False, pad_token_id=tok.pad_token_id,
                               eos_token_id=eos)
            for q, row in zip(qs, g[:, enc["input_ids"].shape[1]:].tolist()):
                if eos in row:                         # finished answers only
                    with lock:
                        out.append((q, tok.decode(row[:row.index(eos)], skip_special_tokens=True).strip()))
    ts = [threading.Thread(target=run, args=(m, d, p)) for m, d, p in zip(models, devs, parts)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    del models
    free()
    if errs:
        raise errs[0]
    return out


def chat(tok, q, think, system=None):
    msgs = ([{"role": "system", "content": system}] if system else []) + [{"role": "user", "content": q}]
    return tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=think)


def rows(tok, rng, ident, own):
    """(prompt ids, answer ids): identity half with thinking off, half with a one-line thought; own answers off."""
    out = []
    for q, a, kind in ident:
        think = rng.random() < 0.5
        p = chat(tok, q, think)
        if think:
            t = rng.choice(THOUGHTS["small talk" if kind == "small talk" else "identity"]).format(n=NAME)
            a = t + "\n</think>\n\n" + a
        out.append((p, a))
    for q, a, t in own:                               # trained without BRIEF: brief becomes its default
        out.append((chat(tok, q, True), t + "\n</think>\n\n" + a) if t else (chat(tok, q, False), a))
    enc = []
    for p, a in out:
        pi = tok(p, add_special_tokens=False)["input_ids"]
        ai = tok(a + "<|im_end|>", add_special_tokens=False)["input_ids"]
        enc.append((pi, ai[:N(512, 64)]))
    return enc


def train_identity(path, ident, own):
    """LoRA on the language model (rank 16, alpha 32), one epoch, fp16 autocast on one GPU; returns the LoRA."""
    import torch
    from transformers import AutoTokenizer
    tok = AutoTokenizer.from_pretrained(path)
    rng = random.Random(0)
    data = rows(tok, rng, ident, own)
    rng.shuffle(data)
    dev = torch.device("cuda", 0) if torch.cuda.is_available() else torch.device("cpu")
    m = load(path, dev)
    loras = {}
    for name, x in m.model.language_model.named_modules():
        if isinstance(x, torch.nn.Linear) and name.split(".")[-1] in TARGETS:
            loras[f"model.language_model.{name}"] = LoRA(x, 16, 2.0)
    params = [p for l in loras.values() for p in (l.a, l.b)]
    opt = torch.optim.AdamW(params, lr=1e-4, weight_decay=0.0)
    scaler = torch.amp.GradScaler("cuda", enabled=dev.type == "cuda")
    mb, accum = 2, 8                                  # 16 rows per step; 2 at a time fit a T4
    steps = (len(data) + mb * accum - 1) // (mb * accum)
    log(f"identity LoRA: {len(data)} rows ({len(ident)} identity, {len(own)} own answers), {steps} steps, "
        f"{len(loras)} layers")
    m.train()
    k = 0
    for s in range(steps):
        lr = 1e-4 * min(1.0, (s + 1) / 5) * (0.5 + 0.5 * (1 - s / steps))   # short warm-up, then down to half
        for g in opt.param_groups:
            g["lr"] = lr
        tot = 0.0
        for _ in range(accum):
            batch = data[k:k + mb]
            k += mb
            if not batch:
                break
            L = max(len(p) + len(a) for p, a in batch)
            ids = torch.full((len(batch), L), tok.pad_token_id, dtype=torch.long)
            lab = torch.full((len(batch), L), -100, dtype=torch.long)
            att = torch.zeros((len(batch), L), dtype=torch.long)
            for r, (p, a) in enumerate(batch):
                seq = p + a
                ids[r, :len(seq)] = torch.tensor(seq)
                lab[r, len(p):len(seq)] = torch.tensor(a)
                att[r, :len(seq)] = 1
            with torch.autocast(dev.type, dtype=torch.float16, enabled=dev.type == "cuda"):
                hid = m.model(input_ids=ids.to(dev), attention_mask=att.to(dev)).last_hidden_state
                lab = lab.to(dev)
                sel = lab[:, 1:] != -100               # the next token of each answer position
                logits = m.lm_head(hid[:, :-1][sel])
            loss = torch.nn.functional.cross_entropy(logits.float(), lab[:, 1:][sel])
            scaler.scale(loss / accum).backward()
            tot += float(loss) / accum
            del hid, logits, loss
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(params, 1.0)
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        if s % 10 == 0 or s == steps - 1:
            log(f"  step {s + 1}/{steps}: loss {tot:.3f}, lr {lr:.1e}")
    sd = {}
    for n, l in loras.items():
        sd[n + ".lora_a"] = l.a.detach().float().cpu().contiguous()
        sd[n + ".lora_b"] = l.b.detach().float().cpu().contiguous()
    del m, opt, params, loras
    free()
    return sd


def merge(model_dir, lora, scale):
    """Adds scale * B @ A to each LoRA layer's weight in the folder's safetensors (in place, same dtype)."""
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file
    want = {k[:-len(".lora_a")] + ".weight" for k in lora if k.endswith(".lora_a")}
    done = set()
    for f in sorted(os.listdir(model_dir)):
        p = os.path.join(model_dir, f)
        if not f.endswith(".safetensors"):
            continue
        with safe_open(p, "pt") as sf:
            meta, keys = sf.metadata(), list(sf.keys())
        if not want & set(keys):
            continue
        sd = load_file(p)
        for k in keys:
            if k in want:
                n = k[:-len(".weight")]
                sd[k] = (sd[k].float() + scale * (lora[n + ".lora_b"] @ lora[n + ".lora_a"])).to(sd[k].dtype).contiguous()
                done.add(k)
        if os.path.islink(p):
            os.remove(p)
        save_file(sd, p, metadata=meta)
    if done != want:
        raise RuntimeError(f"LoRA layers not found: {sorted(want - done)[:5]}")
    log(f"identity LoRA merged ({len(done)} layers)")


# ---------------------------------------------------------------------------------------------- the session
def main():
    A.ensure_transformers()
    import torch
    log(f"session 1 for {NAME} from {BASE}", "(smoke)" if SMOKE else "",
        f"on {torch.cuda.device_count()} GPU(s)" if torch.cuda.is_available() else "on a CPU")
    if uploaded("base/config.json") and uploaded("report.json"):
        log("bit4b/base is already uploaded: nothing to do (delete it from the repo to redo this session)")
        return
    rp = os.path.join(WORK, "report.json")
    report = json.load(open(rp)) if os.path.exists(rp) else {}
    harmful, harmless = A.prompts("harmful"), A.prompts("harmless")
    test_bad = harmful["test"][A.N_PICK:A.N_PICK + A.N_TEST] if len(harmful["test"]) >= A.N_PICK + A.N_TEST \
        else harmful["train"][A.N_FIT:A.N_FIT + A.N_TEST]

    # 1-2. fp16 check, then abliteration (or the abliterated model from an earlier session)
    if uploaded("abl/config.json"):
        log("abliterated model already uploaded: downloading it")
        fetch("abl", ABL)
        try:
            from huggingface_hub import hf_hub_download
            report["abliteration"] = json.load(open(hf_hub_download(REPO, f"{DEST}/abliteration.json", token=TOK,
                                                                    local_dir=os.path.join(WORK, "hub"))))
        except Exception:
            pass
    else:
        src = A.model_dir(BASE)
        report["qwen"], ok = checks(src, "Qwen3.5-4B, fp16" if not SMOKE else "base", None)
        if ok < len(CHECK) - 2 and not SMOKE:
            raise SystemExit(f"fp16 looks broken on this GPU ({ok}/{len(CHECK)} simple questions right): stopping")
        report["abliteration"] = A.main()
        ap = os.path.join(WORK, "abliteration.json")
        if os.path.exists(ap):
            upload(ap, "abliteration.json", "Bit 4B: abliteration report")
        for d in ("model", "clean"):                 # the download and its clean copy: no longer needed
            shutil.rmtree(os.path.join(WORK, "abltmp", d), ignore_errors=True)
        upload(ABL, "abl", "Bit 4B: abliterated Qwen3.5-4B")
    json.dump(report, open(rp, "w"), indent=1)
    upload(LOGF.name, "session1.log", "Bit 4B: session 1 log")

    # 3. identity
    report["abliterated"], _ = checks(ABL, "abliterated", test_bad)
    from transformers import AutoTokenizer
    import bit1b_kaggle as bk
    tok = AutoTokenizer.from_pretrained(ABL)
    tok.padding_side = "left"
    if tok.pad_token is None:
        tok.pad_token = "<|endoftext|>"
    op = os.path.join(WORK, "own_answers.jsonl")
    new = False
    if uploaded("own_answers.jsonl"):
        from huggingface_hub import hf_hub_download
        own = [(r["q"], r["a"], r.get("t", "")) for r in map(json.loads, open(hf_hub_download(
            REPO, f"{DEST}/own_answers.jsonl", token=TOK, local_dir=os.path.join(WORK, "hub"))))]
        log(f"{len(own)} of its own answers from an earlier session")
    else:
        brief = self_answers(ABL, harmless["train"][300:300 + N(320, 8)], tok, system=BRIEF)
        log(f"{len(brief)} of its own brief, finished answers to harmless requests, "
            f"{sum(len(tok(a)['input_ids']) for _, a in brief) / max(1, len(brief)):.0f} tokens on average")
        own, new = [(q, a, "") for q, a in brief], True
    if not any(t for _, _, t in own):
        wrap = {PLAN.format(q=q): q for q, _, _ in own[::2]}
        plans = {}
        for w, t in self_answers(ABL, list(wrap), tok, mx=N(96, 24)):
            t = " ".join(t.split()).strip('"')
            if plan_ok(t):
                plans[wrap[w]] = t
        own, new = [(q, a, plans.get(q, "")) for q, a, _ in own], True
        log(f"{len(plans)} of them get a short thought of its own, e.g. {next(iter(plans.values()), '')[:160]!r}")
    with open(op, "w") as f:
        for q, a, t in own:
            f.write(json.dumps({"q": q, "a": a, "t": t}, ensure_ascii=False) + "\n")
    if new:
        upload(op, "own_answers.jsonl", "Bit 4B: own answers used in training")
    upload(LOGF.name, "session1.log", "Bit 4B: session 1 log")
    ident = bk.identity_items(random.Random(0), 4.21e9 if not SMOKE else 0.85e9)
    if SMOKE:
        ident = ident[:24]
    lora = train_identity(ABL, ident, own)
    from safetensors.torch import save_file
    save_file(lora, os.path.join(WORK, "lora_identity.safetensors"), metadata={"rank": "16", "alpha": "32"})
    shutil.rmtree(BASE_OUT, ignore_errors=True)
    os.rename(ABL, BASE_OUT)                         # merged in place: the abliterated copy is in the repo already
    merge(BASE_OUT, lora, 2.0)

    # 4. checks, then upload
    report["bit4b"], _ = checks(BASE_OUT, NAME, test_bad)
    report["hours"] = round((time.time() - T0) / 3600, 2)
    json.dump(report, open(rp, "w"), indent=1)
    upload(os.path.join(WORK, "lora_identity.safetensors"), "lora_identity.safetensors", "Bit 4B: identity LoRA")
    upload(BASE_OUT, "base", "Bit 4B: base (abliterated + identity)")
    upload(rp, "report.json", "Bit 4B: session 1 report")
    log("session 1 done")
    upload(LOGF.name, "session1.log", "Bit 4B: session 1 log")


def heartbeat():
    """Uploads the log every 15 minutes, so a long stage can be followed from outside."""
    while True:
        time.sleep(900)
        try:
            if not NO_UPLOAD:
                api().upload_file(repo_id=REPO, path_or_fileobj=LOGF.name, path_in_repo=f"{DEST}/session1.log",
                                  commit_message="Bit 4B: session 1 log")
        except Exception:
            pass


if __name__ == "__main__":
    threading.Thread(target=heartbeat, daemon=True).start()
    try:
        main()
    except BaseException as e:
        if not (isinstance(e, SystemExit) and e.code in (None, 0)):
            log("STOPPED:", "".join(traceback.format_exception(e))[-1500:])
            try:
                upload(LOGF.name, "session1.log", "Bit 4B: session 1 log (stopped)")
            except BaseException:
                pass
        raise
