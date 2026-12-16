"""CPU polish: carry on training a Bit LoRA with supervised replies (bit_cpu_sft_data.py's mix), on a plain CPU.

    python3 -I bit_cpu_sft.py MODEL_DIR INIT_LORA DATA.jsonl OUT_DIR [EPOCHS]

MODEL_DIR is the base the LoRA was trained on (bf16 safetensors). INIT_LORA (rank 16, alpha 32, the GRPO script's
.lora_a / .lora_b keys) is loaded and trained further, so the result is again one rank-16 LoRA on that base: the
merge script, the GGUF adapter converter and the GRPO script all take it as they are.
bf16 weights with autocast (the CPU's AMX units do the matmuls), LoRA weights and Adam in fp32, gradient
checkpointing, loss on the reply tokens only, the reply in the chat template's no-thinking form, exactly as the app
asks. Saves OUT_DIR/lora.safetensors every SAVE steps and at the end; a stopped run carries on from it.
Env: LR (default 5e-5), ACCUM (8), SAVE (10), MAXLEN (768), LIMIT (first N lines, for a speed check).
A line may carry a weight "w" (default 1): its reply's loss is multiplied by it, so bit_rl_rollouts.py's lines
(w = the answer's score minus its group's mean) make this a policy-gradient RL step: minus weights push answers down.
"""
import json
import math
import os
import random
import sys
import time

import torch
from safetensors.torch import load_file, save_file
from transformers import AutoModelForImageTextToText, AutoTokenizer

MD, INIT, DATA, OUT = sys.argv[1:5]
EPOCHS = float(sys.argv[5]) if len(sys.argv) > 5 else 1.0
LR, ACCUM = float(os.environ.get("LR", "5e-5")), int(os.environ.get("ACCUM", "8"))
SAVE, MAXLEN = int(os.environ.get("SAVE", "10")), int(os.environ.get("MAXLEN", "768"))
LIMIT = int(os.environ.get("LIMIT", "0"))
os.makedirs(OUT, exist_ok=True)
torch.set_num_threads(os.cpu_count())
LOGF = open(os.path.join(OUT, "train.log"), "a")


def log(*a):
    s = time.strftime("%H:%M:%S ") + " ".join(str(x) for x in a)
    print(s, flush=True)
    LOGF.write(s + "\n")
    LOGF.flush()


tok = AutoTokenizer.from_pretrained(MD)
END = "<|im_end|>"
rows = [json.loads(x) for x in open(DATA) if x.strip()]
if LIMIT:
    rows = rows[:LIMIT]
ex = []
for r in rows:
    p = tok.apply_chat_template(r["msgs"], tokenize=False, add_generation_prompt=True, enable_thinking=False)
    pi = tok(p, add_special_tokens=False)["input_ids"]
    ai = tok(r["answer"].strip() + END, add_special_tokens=False)["input_ids"]
    if len(pi) + len(ai) <= MAXLEN:
        ex.append((pi, ai, r["kind"], float(r.get("w", 1.0))))
log(f"{len(ex)} of {len(rows)} examples fit in {MAXLEN} tokens; kinds",
    {k: sum(e[2] == k for e in ex) for k in sorted({e[2] for e in ex})})

m = AutoModelForImageTextToText.from_pretrained(MD, dtype=torch.bfloat16)
m.model.visual = None                     # text only: frees the vision tower's memory
for p in m.parameters():
    p.requires_grad_(False)
for x in m.modules():                     # norms and other small tensors in fp32, as the GRPO script runs them
    if not isinstance(x, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)):
        for t in list(x.parameters(recurse=False)) + list(x.buffers(recurse=False)):
            if t.is_floating_point() and t.dtype != torch.float32:
                t.data = t.data.float()


class LoRA:
    def __init__(self, lin, a, b, scale):
        self.a, self.b, self.scale = torch.nn.Parameter(a.float()), torch.nn.Parameter(b.float()), scale
        fwd = lin.forward

        def f(x):
            y = fwd(x)
            return y + (self.scale * ((x.to(self.a.dtype) @ self.a.t()) @ self.b.t())).to(y.dtype)
        lin.forward = f


resume = os.path.join(OUT, "lora.safetensors")
start = load_file(resume) if os.path.exists(resume) else load_file(INIT)
state = json.load(open(os.path.join(OUT, "state.json"))) if os.path.exists(resume) else {"step": 0}
loras = {}
for n in sorted(k[:-len(".lora_a")] for k in start if k.endswith(".lora_a")):
    loras[n] = LoRA(m.get_submodule(n), start[n + ".lora_a"], start[n + ".lora_b"], 2.0)
params = [p for l in loras.values() for p in (l.a, l.b)]
log(f"{len(loras)} LoRA modules from {'the saved run' if os.path.exists(resume) else os.path.basename(INIT)},",
    f"{sum(p.numel() for p in params) / 1e6:.1f} M trainable, step {state['step']}")
m.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
m.config.use_cache = False
m.train()

opt = torch.optim.AdamW(params, lr=LR, weight_decay=0.0, betas=(0.9, 0.99))
if os.path.exists(os.path.join(OUT, "opt.pt")) and os.path.exists(resume):
    opt.load_state_dict(torch.load(os.path.join(OUT, "opt.pt")))
order = []
for e in range(math.ceil(EPOCHS)):
    o = list(range(len(ex)))
    random.Random(100 + e).shuffle(o)
    order += o
order = order[:int(len(ex) * EPOCHS)]
total = len(order) // ACCUM
warm = max(1, total // 20)


def save(step):
    out = {}
    for n, l in loras.items():
        out[n + ".lora_a"], out[n + ".lora_b"] = l.a.detach().contiguous(), l.b.detach().contiguous()
    rank = next(iter(loras.values())).a.shape[0]
    save_file(out, resume + ".tmp", metadata={"rank": str(rank), "alpha": str(2 * rank)})   # scale 2, as loaded
    os.replace(resume + ".tmp", resume)
    torch.save(opt.state_dict(), os.path.join(OUT, "opt.pt"))
    json.dump({"step": step, "total": total}, open(os.path.join(OUT, "state.json"), "w"))


t0, step = time.time(), state["step"]
while step < total:
    lr = LR * min(1.0, (step + 1) / warm) * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * step / total)))
    for g in opt.param_groups:
        g["lr"] = lr
    batch, loss_sum, ntok = order[step * ACCUM:(step + 1) * ACCUM], 0.0, 0
    n_ans = sum(len(ex[i][1]) for i in batch)
    for i in batch:
        pi, ai, _, w = ex[i]
        ids = torch.tensor([pi + ai])
        lab = torch.tensor([[-100] * len(pi) + ai])
        with torch.autocast("cpu", dtype=torch.bfloat16):
            logits = m(input_ids=ids, logits_to_keep=len(ai) + 1).logits[:, :-1].float()
        loss = torch.nn.functional.cross_entropy(logits.reshape(-1, logits.shape[-1]), lab[:, -len(ai):].reshape(-1),
                                                 reduction="sum") * w / n_ans
        loss.backward()
        loss_sum += loss.item() * n_ans
        ntok += len(ai)
    torch.nn.utils.clip_grad_norm_(params, 1.0)
    opt.step()
    opt.zero_grad(set_to_none=True)
    step += 1
    dt = (time.time() - t0) / (step - state["step"])
    log(f"step {step}/{total} loss {loss_sum / ntok:.4f} lr {lr:.2e} | {dt:.0f} s/step, {(total - step) * dt / 60:.0f} min left")
    if step % SAVE == 0 or step == total:
        save(step)
log("TRAIN DONE", step)
