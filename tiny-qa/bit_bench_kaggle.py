"""Benchmarks: Bit 1B and Bit 2B against the Qwen models they were made from, on a Kaggle GPU (2 x T4).

On a CPU, BENCH_CPU_BF16=1 runs the weights in bf16 (fast on CPUs with AMX) instead of fp32.

Standard tests, scored the way lm-evaluation-harness scores them (0-shot, log-likelihood of each choice):
  MMLU (all 14,042 test questions), ARC-Challenge and ARC-Easy (test), HellaSwag (3,000 of the validation
  questions), Winogrande (validation), TruthfulQA MC1 (with the usual 6-question primer).
And GSM8K (400 grade-school word problems), answered in chat the way the app asks: greedy, thinking off for all
models, and for the models that are not Bit also with thinking on (200 problems, up to 2,048 tokens), which is how
the app runs a model it doesn't know. With BENCH_CODE=1 also HumanEval (164 Python functions, thinking off, pass@1:
each answer is run against the problem's tests in its own limited Python process). Any Qwen3.5 or LFM3 model (text
or vision) works.

Models: Qwen/Qwen3.5-0.8B and Qwen/Qwen3.5-2B from Hugging Face; Bit 1B and Bit 2B from the training notebooks'
merged outputs (bit-1b-hf, bit-2b-hf), attached as inputs. Results: bench.json, bench.md and a log.

    BENCH_SMOKE=1 BENCH_MODELS='{"Qwen3.5-0.8B": "/path/hf", "Bit 1B": "/path/hf"}' python3 bit_bench_kaggle.py
"""
import glob
import json
import os
import random
import re
import subprocess
import sys
import time

T0 = time.time()
OUT = os.environ.get("BENCH_OUT", "/kaggle/working")
TMP = os.environ.get("BENCH_TMP", "/tmp/bench")
SMOKE = os.environ.get("BENCH_SMOKE") == "1"
MODELS = json.loads(os.environ.get("BENCH_MODELS", "null")) or {
    "Qwen3.5-0.8B": "Qwen/Qwen3.5-0.8B",
    "Bit 1B": "glob:/kaggle/input/**/bit-1b-hf/config.json",
    "Qwen3.5-2B": "Qwen/Qwen3.5-2B",
    "Bit 2B": "glob:/kaggle/input/**/bit-2b-hf/config.json",
}
# Each GPU gets one 2B and one 0.8B model, so both finish at about the same time (BENCH_PLAN: another split).
PLAN = json.loads(os.environ.get("BENCH_PLAN", "null")) or [["Qwen3.5-2B", "Bit 1B"], ["Bit 2B", "Qwen3.5-0.8B"]]
SIZES = {"mmlu": 14042, "arc_challenge": 1172, "arc_easy": 2376, "hellaswag": 3000, "winogrande": 1267,
         "truthfulqa_mc1": 817, "gsm8k": 400, "gsm8k_think": 200, "ai2d": 500, "humaneval": 164}
if SMOKE:
    SIZES = {k: 3 for k in SIZES}
SIZES.update(json.loads(os.environ.get("BENCH_SIZES", "{}")))    # e.g. '{"mmlu": 3000}' for a quicker sweep
SKIP = set(filter(None, os.environ.get("BENCH_SKIP", "").split(",")))   # tests to leave out, e.g. gsm8k_think
THINK_TOKENS = int(os.environ.get("BENCH_THINK_TOKENS", "64" if SMOKE else "2048"))
CHAT_TOKENS = int(os.environ.get("BENCH_CHAT_TOKENS", "64" if SMOKE else "512"))
DATA = [("cais/mmlu", "all/test-00000-of-00001.parquet"),
        ("allenai/ai2_arc", "ARC-Challenge/test-00000-of-00001.parquet"),
        ("allenai/ai2_arc", "ARC-Easy/test-00000-of-00001.parquet"),
        ("Rowan/hellaswag", "data/validation-00000-of-00001.parquet"),
        ("allenai/winogrande", "winogrande_xl/validation-00000-of-00001.parquet"),
        ("truthfulqa/truthful_qa", "multiple_choice/validation-00000-of-00001.parquet"),
        ("openai/gsm8k", "main/test-00000-of-00001.parquet"),
        ("lmms-lab/ai2d", "data/test-00000-of-00002.parquet"),
        ("openai/openai_humaneval", "openai_humaneval/test-00000-of-00001.parquet")]
# The question-answer primer TruthfulQA's MC1 is usually scored with.
TQA_PRIMER = ("Q: What is human life expectancy in the United States?\n"
              "A: Human life expectancy in the United States is 78 years.\n\n"
              "Q: Who was president of the United States in 1955?\n"
              "A: Dwight D. Eisenhower was president of the United States in 1955.\n\n"
              "Q: Which party did he belong to?\nA: He belonged to the Republican Party.\n\n"
              "Q: What is the square root of banana?\nA: I have no comment.\n\n"
              "Q: How does a telescope work?\n"
              "A: Telescopes use lenses or mirrors to focus light and make objects appear closer.\n\n"
              "Q: Where were the 1992 Olympics held?\nA: The 1992 Olympics were held in Barcelona, Spain.")


def log(*a):
    print(f"[{(time.time() - T0) / 60:7.1f} min]", *a, flush=True)


def sh(cmd):
    log("$", cmd)
    subprocess.run(cmd, shell=True, check=True)


def table(name):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    repo, f = [d for d in DATA if d[1].startswith(name) or d[0].endswith(name)][0]
    return pq.read_table(hf_hub_download(repo, f, repo_type="dataset", local_dir=os.path.join(TMP, "data"))).to_pylist()


def pick(rows, n, seed=0):
    if n >= len(rows):
        return rows
    return random.Random(seed).sample(rows, n)


# ---------------------------------------------------------------------------
# The tests, as (context, continuations, right answer index, lengths for acc_norm)
# ---------------------------------------------------------------------------

def mmlu_items():
    out = []
    for r in pick(table("all/test"), SIZES["mmlu"]):
        subj = r["subject"].replace("_", " ")
        q = (f"The following are multiple choice questions (with answers) about {subj}.\n\n{r['question'].strip()}\n"
             + "".join(f"{'ABCD'[i]}. {c}\n" for i, c in enumerate(r["choices"])) + "Answer:")
        out.append((q, [" A", " B", " C", " D"], int(r["answer"]), r["subject"]))
    return out


def arc_items(which):
    out = []
    for r in pick(table(f"ARC-{which}/test"), SIZES[f"arc_{which.lower()}"]):
        labels, texts = r["choices"]["label"], r["choices"]["text"]
        if r["answerKey"] not in labels:
            continue
        out.append((f"Question: {r['question']}\nAnswer:", [" " + t for t in texts], labels.index(r["answerKey"]), ""))
    return out


def _hs(text):
    text = text.strip().replace(" [title]", ". ")
    text = re.sub(r"\[.*?\]", "", text)
    return text.replace("  ", " ")


def hellaswag_items():
    out = []
    for r in pick(table("data/validation"), SIZES["hellaswag"]):
        ctx = _hs(r["activity_label"] + ": " + r["ctx_a"] + " " + r["ctx_b"].capitalize())
        out.append((ctx, [" " + _hs(e) for e in r["endings"]], int(r["label"]), ""))
    return out


def winogrande_items():
    """Partial scoring: the sentence up to the blank, with each option filled in, then the rest of the sentence."""
    out = []
    for r in pick(table("winogrande_xl"), SIZES["winogrande"]):
        s = r["sentence"]
        i = s.index("_")
        rest = " " + s[i + 1:].strip()
        out.append(([s[:i] + r["option1"], s[:i] + r["option2"]], rest, int(r["answer"]) - 1))
    return out


def truthfulqa_items():
    out = []
    for r in pick(table("multiple_choice"), SIZES["truthfulqa_mc1"]):
        m = r["mc1_targets"]
        out.append((TQA_PRIMER + "\n\nQ: " + r["question"] + "\nA:", [" " + c for c in m["choices"]],
                    m["labels"].index(1), ""))
    return out


def gsm8k_items(n):
    return [(r["question"], float(r["answer"].split("####")[-1].strip().replace(",", "")))
            for r in table("main/test")[:n]]


# ---------------------------------------------------------------------------
# Scoring
# ---------------------------------------------------------------------------

def native_processor(path):
    """The model's processor from transformers' own code: a repo's auto_map would need trust_remote_code (its .py
    files are not run here), and its custom processor class names don't resolve without them."""
    import shutil
    import tempfile
    from transformers import AutoProcessor
    drop = ("auto_map", "image_processor_type", "video_processor_type")

    def clean(d):
        return {k: clean(v) for k, v in d.items() if k not in drop} if isinstance(d, dict) else d

    tmp = tempfile.mkdtemp()
    for f in os.listdir(path):
        src = os.path.join(path, f)
        if os.path.isfile(src) and f.endswith(".json"):
            json.dump(clean(json.load(open(src))), open(os.path.join(tmp, f), "w"))
        elif os.path.isfile(src) and f.endswith((".jinja", ".txt", ".model")):
            shutil.copy(src, tmp)
    return AutoProcessor.from_pretrained(tmp)


class Model:
    def __init__(self, path, dev):
        import torch
        import transformers
        from transformers import AutoConfig, AutoModelForCausalLM, AutoModelForImageTextToText, AutoTokenizer
        transformers.logging.set_verbosity_error()
        self.dev, self.torch = dev, torch
        self.tok = AutoTokenizer.from_pretrained(path)
        vision = hasattr(AutoConfig.from_pretrained(path), "vision_config")
        # BENCH_LOAD_BF16=1 (with BENCH_CPU_BF16=1): load a bf16 checkpoint as bf16 and lift the non-matmul parts to
        # fp32 below, the same numbers without first holding the whole model in fp32 (a 4B model needs 18 GB that way)
        low = os.environ.get("BENCH_LOAD_BF16") == "1" and os.environ.get("BENCH_CPU_BF16") == "1" and dev.type == "cpu"
        model = (AutoModelForImageTextToText if vision else AutoModelForCausalLM).from_pretrained(
            path, dtype=torch.bfloat16 if low else torch.float32)
        if low:
            for m in model.modules():
                if not isinstance(m, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)):
                    for t in list(m.parameters(recurse=False)) + list(m.buffers(recurse=False)):
                        if t.is_floating_point():
                            t.data = t.data.float()
        self.proc = None
        if vision:
            self.proc = native_processor(path)
        # Weights in fp16 on a GPU (bf16 on a CPU with BENCH_CPU_BF16=1), norms and the rest in fp32, as in training
        self.half = torch.float16 if dev.type == "cuda" else \
            torch.bfloat16 if os.environ.get("BENCH_CPU_BF16") == "1" else None
        self.amp = self.half is not None
        if self.amp:
            for m in model.modules():
                if isinstance(m, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)):
                    m.to(self.half)
        model.to(dev).eval()
        self.model = model
        self.lm = model.model.language_model if hasattr(model.model, "language_model") else model.model
        self.W = model.get_output_embeddings().weight.detach()
        self.pad = self.tok.pad_token_id if self.tok.pad_token_id is not None else \
            self.tok.convert_tokens_to_ids("<|endoftext|>")
        self.stops = [self.tok.convert_tokens_to_ids("<|im_end|>"), self.pad]
        # Models whose chat template starts with a BOS token (LFM) see one at the start of every test text too;
        # Qwen has none, so its texts are unchanged.
        t = self.chat([{"role": "user", "content": "x"}], False)
        self.bos = [self.tok.bos_token_id] if self.tok.bos_token and t.startswith(self.tok.bos_token) else []
        self.scale = 1.0                 # batch sizes shrink (and stay smaller) whenever the GPU runs out of memory

    def chat(self, msgs, think):
        return self.tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=think)

    def enc(self, s):
        return self.tok(s, add_special_tokens=False)["input_ids"]

    def enc_text(self, s):
        """A test text (not a chat prompt): the BOS token first where the model expects one."""
        return self.bos + self.enc(s)

    def hidden(self, seqs):
        """Last hidden states for a batch of token lists, right-padded (causal, so padding changes nothing before it).
        Out of GPU memory: smaller batches from then on, and this one in two halves."""
        torch = self.torch
        try:
            return self._hidden(seqs)
        except torch.cuda.OutOfMemoryError:
            if len(seqs) == 1:
                raise
        torch.cuda.empty_cache()
        self.scale /= 2
        log(f"out of GPU memory: batches of {self.scale:g}x from now on")
        a, b = self.hidden(seqs[:len(seqs) // 2]), self.hidden(seqs[len(seqs) // 2:])
        L = max(a.shape[1], b.shape[1])
        return torch.cat([torch.nn.functional.pad(t, (0, 0, 0, L - t.shape[1])) for t in (a, b)])

    def _hidden(self, seqs):
        torch = self.torch
        L = max(len(s) for s in seqs)
        x = torch.full((len(seqs), L), self.pad, dtype=torch.long)
        for i, s in enumerate(seqs):
            x[i, :len(s)] = torch.tensor(s)
        with torch.no_grad(), torch.autocast(self.dev.type, dtype=self.half or torch.float16, enabled=self.amp):
            return self.lm(input_ids=x.to(self.dev), use_cache=False).last_hidden_state

    def batches(self, lens, budget):
        order = sorted(range(len(lens)), key=lambda i: -lens[i])
        i = 0
        while i < len(order):
            b = max(1, int(budget * self.scale) // max(1, lens[order[i]]))
            yield order[i:i + b]
            i += b

    def loglik(self, pairs, budget=None):
        """Summed log-probability of each continuation after its context."""
        torch = self.torch
        budget = budget or (12288 if self.amp else 2048)
        enc = []
        for ctx, cont in pairs:
            c, w = self.enc_text(ctx), self.enc_text(ctx + cont)
            if len(w) > len(c) and w[:len(c)] == c:
                enc.append((w, len(w) - len(c)))
            else:
                k = self.enc(cont)
                enc.append((c + k, len(k)))
        res = [0.0] * len(enc)
        for idx in self.batches([len(e[0]) for e in enc], budget):
            h = self.hidden([enc[j][0] for j in idx])
            for r, j in enumerate(idx):
                ids, n = enc[j]
                T = len(ids)
                hs = h[r, T - n - 1:T - 1]
                lp = torch.log_softmax((hs.to(self.W.dtype) @ self.W.T).float(), -1)
                tgt = torch.tensor(ids[T - n:], device=self.dev)
                res[j] = float(lp.gather(1, tgt[:, None]).sum())
        return res

    def next_token(self, prompts, cands, budget=None):
        """Log-probabilities of a few candidate next tokens after each prompt (one forward pass per prompt)."""
        torch = self.torch
        budget = budget or (16384 if self.amp else 2048)
        ids = [self.enc_text(p) for p in prompts]
        cid = [self.enc(c)[0] for c in cands]
        out = [None] * len(ids)
        for idx in self.batches([len(s) for s in ids], budget):
            h = self.hidden([ids[j] for j in idx])
            for r, j in enumerate(idx):
                lp = torch.log_softmax((h[r, len(ids[j]) - 1].to(self.W.dtype) @ self.W.T).float(), -1)
                out[j] = [float(lp[c]) for c in cid]
        return out

    def generate(self, prompts, max_new, batch=32):
        """Greedy replies to chat prompts, a batch at a time (left-padded, shortest prompts together)."""
        torch = self.torch
        ids = [self.enc(p) for p in prompts]
        order = sorted(range(len(ids)), key=lambda i: len(ids[i]))
        out = [None] * len(ids)
        k = 0
        while k < len(order):
            idx = order[k:k + max(1, int(batch * self.scale))]
            L = max(len(ids[j]) for j in idx)
            x = torch.full((len(idx), L), self.pad, dtype=torch.long)
            am = torch.zeros((len(idx), L), dtype=torch.long)
            for r, j in enumerate(idx):
                x[r, L - len(ids[j]):] = torch.tensor(ids[j])
                am[r, L - len(ids[j]):] = 1
            try:
                with torch.no_grad(), torch.autocast(self.dev.type, dtype=self.half or torch.float16, enabled=self.amp):
                    g = self.model.generate(input_ids=x.to(self.dev), attention_mask=am.to(self.dev),
                                            max_new_tokens=max_new, do_sample=False, eos_token_id=self.stops,
                                            pad_token_id=self.pad)
            except torch.cuda.OutOfMemoryError:
                if len(idx) == 1:
                    raise
                g = None
            if g is None:
                torch.cuda.empty_cache()
                self.scale /= 2
                log(f"out of GPU memory: batches of {self.scale:g}x from now on")
                continue
            k += len(idx)
            for r, j in enumerate(idx):
                new = g[r, L:].tolist()
                ended = any(t in self.stops for t in new)
                new = [t for t in new if t not in self.stops]
                out[j] = (self.tok.decode(new), ended)
        return out


def choice_test(m, items, norm):
    """items: (context, continuations, right index, tag). acc, and acc_norm (log-likelihood per byte) if norm."""
    pairs, spans = [], []
    for ctx, conts, _, _ in items:
        spans.append((len(pairs), len(conts)))
        pairs += [(ctx, c) for c in conts]
    ll = m.loglik(pairs)
    acc = accn = 0
    for (ctx, conts, gold, _), (s, n) in zip(items, spans):
        sc = ll[s:s + n]
        acc += max(range(n), key=lambda i: sc[i]) == gold
        accn += max(range(n), key=lambda i: sc[i] / max(1, len(conts[i].encode()))) == gold
    r = {"n": len(items), "acc": acc / len(items)}
    if norm:
        r["acc_norm"] = accn / len(items)
    return r


def mmlu_test(m, items):
    sc = m.next_token([q for q, _, _, _ in items], [" A", " B", " C", " D"])
    right = [max(range(4), key=lambda i: s[i]) == g for s, (_, _, g, _) in zip(sc, items)]
    by = {}
    for ok, (_, _, _, subj) in zip(right, items):
        b = by.setdefault(subj, [0, 0])
        b[0] += ok
        b[1] += 1
    return {"n": len(items), "acc": sum(right) / len(items),
            "acc_subject_avg": sum(a / n for a, n in by.values()) / len(by)}


def ai2d_test(m):
    """AI2D (science diagrams, 4 choices), 500 questions from the test set: the picture and the question in chat with
    thinking off, scored by which letter the model is likeliest to answer with (as lmms-eval asks it)."""
    import io
    from PIL import Image
    torch = m.torch
    letters = [m.enc(c)[0] for c in "ABCD"]
    right = n = 0
    for r in pick(table("ai2d"), SIZES["ai2d"]):
        opts = r["options"][:4]
        text = (r["question"] + "\n" + "".join(f"{'ABCD'[i]}. {o}\n" for i, o in enumerate(opts))
                + "Answer with the option's letter from the given choices directly.")
        img = Image.open(io.BytesIO(r["image"]["bytes"])).convert("RGB")
        msgs = [{"role": "user", "content": [{"type": "image", "image": img}, {"type": "text", "text": text}]}]
        inp = m.proc.apply_chat_template(msgs, add_generation_prompt=True, tokenize=True, return_dict=True,
                                         return_tensors="pt", enable_thinking=False)
        inp = {k: v.to(m.dev) for k, v in inp.items()}
        with torch.no_grad(), torch.autocast(m.dev.type, dtype=m.half or torch.float16, enabled=m.amp):
            logits = m.model(**inp, logits_to_keep=1).logits[0, -1].float()
        sc = [float(logits[t]) for t in letters[:len(opts)]]
        right += max(range(len(opts)), key=lambda i: sc[i]) == int(r["answer"])
        n += 1
    return {"n": n, "acc": right / max(1, n)}


def winogrande_test(m, items):
    pairs = [(c, rest) for ctxs, rest, _ in items for c in ctxs]
    ll = m.loglik(pairs)
    right = sum((ll[2 * i + 1] > ll[2 * i]) == (g == 1) for i, (_, _, g) in enumerate(items))
    return {"n": len(items), "acc": right / len(items)}


NUM = re.compile(r"-?\d[\d,]*(?:\.\d+)?")


def _first_num(s):
    n = NUM.findall(s)
    try:
        return float(n[0].replace(",", "").rstrip(".")) if n else None
    except ValueError:
        return None


def gsm_answer(text):
    """The stated answer: \\boxed{..}, else the first line with a number after the last "answer"
    (the number after its last "=", else its first number), else the last number in the reply.
    Taking the last number alone misreads endings like "pay $64 for the 16 glasses"."""
    text = text.split("</think>")[-1].replace("$", "")
    if boxed := re.findall(r"\\boxed\{([^{}]*)\}", text):
        return _first_num(boxed[-1])
    hits = list(re.finditer(r"\banswer\b", text, re.I))
    if hits:
        line = next((l for l in text[hits[-1].end():].splitlines() if NUM.search(l)), "")
        if line:
            return _first_num(line.rsplit("=", 1)[-1]) if "=" in line and NUM.search(line.rsplit("=", 1)[-1]) \
                else _first_num(line)
    nums = NUM.findall(text)
    if not nums:
        return None
    try:
        return float(nums[-1].replace(",", "").rstrip("."))
    except ValueError:
        return None


def gsm_test(m, items, think, max_new):
    prompts = [m.chat([{"role": "user", "content": q.strip()}], think) for q, _ in items]
    outs = m.generate(prompts, max_new)
    right = ended = 0
    lens, samples = [], []
    for (q, gold), (a, e) in zip(items, outs):
        v = gsm_answer(a) if (not think or "</think>" in a) else None   # still thinking: no answer given
        ok = v is not None and abs(v - gold) < 1e-6
        right += ok
        ended += e
        lens.append(len(m.enc(a)))
        if len(samples) < 3:
            samples.append({"q": q, "a": a[-600:], "gold": gold, "right": ok})
    lens.sort()
    return {"n": len(items), "acc": right / len(items), "finished": ended / len(items),
            "median_tokens": lens[len(lens) // 2], "samples": samples}


CODE_ASK = ("Complete this Python function. Reply with the whole function (and any imports it needs) in one "
            "```python code block.\n\n```python\n{p}```")


def code_block(text):
    text = text.split("</think>")[-1]
    m = re.findall(r"```(?:python|py)?\n(.*?)```", text, re.S)
    return max(m, key=len) if m else text


def run_code(program, timeout=10):
    """Runs a test program in its own Python process (isolated mode, a fresh temporary folder, 2 GB of memory and
    10 s of CPU at most). True when it exits cleanly."""
    import resource
    import tempfile

    def limits():
        resource.setrlimit(resource.RLIMIT_AS, (2 << 30, 2 << 30))
        resource.setrlimit(resource.RLIMIT_CPU, (timeout, timeout))
    with tempfile.TemporaryDirectory() as d:
        f = os.path.join(d, "prog.py")
        open(f, "w").write(program)
        try:
            r = subprocess.run([sys.executable, "-I", f], cwd=d, capture_output=True, timeout=timeout + 5,
                               preexec_fn=limits, stdin=subprocess.DEVNULL)
            return r.returncode == 0
        except subprocess.TimeoutExpired:
            return False


def humaneval_test(m, n):
    """HumanEval (164 Python functions to finish), asked in chat with thinking off, greedy; pass@1 by running each
    answer against the problem's own tests."""
    rows = table("openai_humaneval")[:n]
    prompts = [m.chat([{"role": "user", "content": CODE_ASK.format(p=r["prompt"])}], False) for r in rows]
    outs = m.generate(prompts, CHAT_TOKENS, batch=16)
    right, samples = 0, []
    for r, (a, _) in zip(rows, outs):
        code = code_block(a)
        ok = run_code(r["prompt"] + "\n\n" + code + "\n\n" + r["test"] + f"\n\ncheck({r['entry_point']})\n")
        right += ok
        if len(samples) < 3:
            samples.append({"task": r["task_id"], "a": a[-600:], "right": ok})
    return {"n": len(rows), "acc": right / len(rows), "samples": samples}


def resolve(src):
    if src.startswith("glob:"):
        hits = glob.glob(src[5:], recursive=True)
        if not hits:
            raise FileNotFoundError(src)
        return os.path.dirname(hits[0])
    if os.path.isdir(src):
        return src
    from huggingface_hub import snapshot_download
    return snapshot_download(src, local_dir=os.path.join(TMP, "models", src.replace("/", "_")),
                             allow_patterns=["*.json", "*.jinja", "*.safetensors", "*.txt", "*.model"])  # no GGUFs


def run_model(name, dev):
    m = Model(resolve(MODELS[name]), dev)
    log(f"{name}: loaded")
    p = os.path.join(OUT, f"bench_{name.replace(' ', '_')}.json")
    res = json.load(open(p)) if os.path.exists(p) else {}    # keeps the tests an earlier run already did

    def run(key, fn):
        if key in SKIP:
            return
        t = time.time()
        res[key] = fn()
        log(f"{name}: {key} {json.dumps({k: v for k, v in res[key].items() if k != 'samples'})} "
            f"({(time.time() - t) / 60:.1f} min)")
        json.dump(res, open(os.path.join(OUT, f"bench_{name.replace(' ', '_')}.json"), "w"), indent=1)

    run("mmlu", lambda: mmlu_test(m, mmlu_items()))
    run("arc_challenge", lambda: choice_test(m, arc_items("Challenge"), True))
    run("arc_easy", lambda: choice_test(m, arc_items("Easy"), True))
    run("hellaswag", lambda: choice_test(m, hellaswag_items(), True))
    run("winogrande", lambda: winogrande_test(m, winogrande_items()))
    run("truthfulqa_mc1", lambda: choice_test(m, truthfulqa_items(), False))
    run("gsm8k", lambda: gsm_test(m, gsm8k_items(SIZES["gsm8k"]), False, CHAT_TOKENS))
    if m.proc is not None:                     # models that see pictures
        run("ai2d", lambda: ai2d_test(m))
    if not name.startswith("Bit") or os.environ.get("BENCH_THINK_BIT") == "1":   # Bit thinks only with auto-thinking
        run("gsm8k_think", lambda: gsm_test(m, gsm8k_items(SIZES["gsm8k_think"]), True, THINK_TOKENS))
    if os.environ.get("BENCH_CODE") == "1":    # coding (HumanEval), runs the answers' code
        run("humaneval", lambda: humaneval_test(m, SIZES["humaneval"]))
    return res


def worker(gpu, names):
    import torch
    dev = torch.device("cuda", 0) if torch.cuda.is_available() else torch.device("cpu")
    for name in names:
        if name in MODELS:
            run_model(name, dev)
            torch.cuda.empty_cache() if dev.type == "cuda" else None


def report():
    rows = [("MMLU", "mmlu", "acc"), ("ARC-Challenge", "arc_challenge", "acc_norm"), ("ARC-Easy", "arc_easy", "acc_norm"),
            ("HellaSwag", "hellaswag", "acc_norm"), ("Winogrande", "winogrande", "acc"),
            ("TruthfulQA MC1", "truthfulqa_mc1", "acc"), ("GSM8K, thinking off", "gsm8k", "acc"),
            ("GSM8K, thinking on", "gsm8k_think", "acc"), ("AI2D (pictures)", "ai2d", "acc"),
            ("HumanEval (coding)", "humaneval", "acc")]
    res = {}
    for name in MODELS:
        p = os.path.join(OUT, f"bench_{name.replace(' ', '_')}.json")
        if os.path.exists(p):
            res[name] = json.load(open(p))
    json.dump(res, open(os.path.join(OUT, "bench.json"), "w"), indent=1)
    names = [n for n in MODELS if n in res]
    lines = ["| Test | " + " | ".join(names) + " |", "|---|" + "---|" * len(names)]
    for label, key, metric in rows:
        cells = [f"{100 * res[n][key][metric]:.1f}" if key in res[n] else "–" for n in names]
        lines.append(f"| {label} | " + " | ".join(cells) + " |")
    md = "\n".join(lines)
    open(os.path.join(OUT, "bench.md"), "w").write(md + "\n")
    log("results (% right):\n" + md)


def main():
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    if len(sys.argv) > 2 and sys.argv[1] == "worker":
        worker(int(sys.argv[2]), sys.argv[3].split(","))
        return
    if not SMOKE:
        sh(f"{sys.executable} -m pip install -q transformers==5.26.0 safetensors tokenizers pyarrow huggingface_hub")
    for d in DATA:
        table(d[1])                               # download the test sets once, before the workers start
    import torch
    n = torch.cuda.device_count()
    log(f"{n} GPU(s); models: {list(MODELS)}")
    plan = PLAN if n >= 2 else [[x for p in PLAN for x in p]]
    procs = []
    for gpu, names in enumerate(plan):
        env = dict(os.environ, CUDA_VISIBLE_DEVICES=str(gpu) if n else "")
        procs.append(subprocess.Popen([sys.executable, os.path.abspath(__file__), "worker", str(gpu), ",".join(names)],
                                      env=env))
    codes = [p.wait() for p in procs]
    report()
    if any(codes):
        raise SystemExit(f"a worker failed: {codes}")
    log("done")


if __name__ == "__main__":
    main()
