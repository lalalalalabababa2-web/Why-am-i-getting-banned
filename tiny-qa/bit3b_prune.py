#!/usr/bin/env python3
"""
Bit 3B, step 1: cut Qwen3.5-4B (4.2B parameters in the language model) down to about 3B.

What goes:
  - whole layers that change the model's state the least on Bit's own kind of text (block influence: 1 minus the
    cosine similarity between a layer's input and output, averaged over the tokens), and
  - in every remaining layer, the MLP neurons that do the least (mean |activation| into down_proj times the norm of
    the down_proj column they feed).
Attention, Gated DeltaNet, the embeddings and the vision tower are kept whole, so pictures still work. The MTP head's
MLP is cut to the same width by weight size alone (it is retrained or left out later).

The cut model is then healed and taught to be Bit by distillation from Bit 4B (bit3b_kaggle.py).

    python3 bit3b_prune.py analyse BASE_DIR CALIB.jsonl STATS.pt      # one forward pass over the calibration text
    python3 bit3b_prune.py cut BASE_DIR STATS.pt OUT_DIR --drop 4 --ffn 6144
    python3 bit3b_prune.py loss MODEL_DIR CALIB.jsonl [--n 64]         # answer loss, to compare cuts
"""
import argparse
import glob
import json
import os
import random
import re
import shutil

import torch


def render(q, a):
    return (f"<|im_start|>user\n{q.strip()}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            f"{a.strip()}<|im_end|>\n")


def calib_texts(path, n, seed=0):
    rows = [json.loads(l) for l in open(path, encoding="utf-8")]
    rows = [r for r in rows if r.get("a") and r.get("q")]
    random.Random(seed).shuffle(rows)
    out = []
    for r in rows[:n]:
        a = re.sub(r"<think>.*?</think>", "", r["a"], flags=re.S).strip()
        out.append(render(r["q"], a))
    return out


def load(model_dir, dtype=torch.bfloat16):
    import transformers
    from transformers import AutoModelForImageTextToText, AutoTokenizer
    transformers.logging.set_verbosity_error()
    tok = AutoTokenizer.from_pretrained(model_dir)
    model = AutoModelForImageTextToText.from_pretrained(model_dir, dtype=dtype)
    model.eval()
    return tok, model, model.model.language_model


def analyse(base, calib, out, n=160, max_len=640):
    torch.set_num_threads(os.cpu_count())
    tok, model, lm = load(base)
    layers = lm.layers
    L, F = len(layers), layers[0].mlp.down_proj.in_features
    bi = torch.zeros(L, dtype=torch.float64)
    act = torch.zeros(L, F, dtype=torch.float64)
    ntok = 0
    state = {}

    def pre(i):
        def f(m, args, kwargs):
            state[i] = (args[0] if args else kwargs["hidden_states"]).detach()
        return f

    def post(i):
        def f(m, args, kwargs, out):
            h_in = state.pop(i).float()
            h_out = (out[0] if isinstance(out, tuple) else out).detach().float()
            cos = torch.nn.functional.cosine_similarity(h_in, h_out, dim=-1)
            bi[i] += float((1 - cos).sum())
        return f

    def down(i):
        def f(m, inp):
            act[i] += inp[0].detach().float().abs().reshape(-1, F).sum(0).double()
        return f
    hooks = []
    for i, layer in enumerate(layers):
        hooks += [layer.register_forward_pre_hook(pre(i), with_kwargs=True),
                  layer.register_forward_hook(post(i), with_kwargs=True),
                  layer.mlp.down_proj.register_forward_pre_hook(down(i))]
    texts = calib_texts(calib, n)
    with torch.no_grad():
        for k, (p, a) in enumerate(texts):
            ids = tok(p + a, add_special_tokens=False, return_tensors="pt")["input_ids"][:, :max_len]
            lm(input_ids=ids, use_cache=False)
            ntok += ids.shape[1]
            if k % 20 == 0:
                print(f"{k}/{len(texts)} texts, {ntok:,} tokens", flush=True)
    for h in hooks:
        h.remove()
    bi /= ntok
    act /= ntok
    dn = torch.stack([layers[i].mlp.down_proj.weight.detach().float().norm(dim=0).double() for i in range(L)])
    torch.save({"bi": bi, "act": act, "down_norm": dn, "tokens": ntok,
                "layer_types": list(lm.config.layer_types) if hasattr(lm.config, "layer_types") else None}, out)
    print("block influence per layer:", " ".join(f"{i}:{float(b):.3f}" for i, b in enumerate(bi)))


def text_config(cfg):
    return cfg["text_config"] if "text_config" in cfg else cfg


def cut(base, stats_path, out, drop, ffn, keep_first=2, keep_last=1):
    st = torch.load(stats_path)
    bi = st["bi"]
    L = len(bi)
    cand = [i for i in range(keep_first, L - keep_last)]
    dropped = sorted(sorted(cand, key=lambda i: float(bi[i]))[:drop])
    write_cut(base, out, dropped, st["act"] * st["down_norm"], ffn)


def write_cut(base, out, dropped, imp, ffn):
    """Writes base without the layers in dropped, every remaining MLP cut to its ffn most important neurons (imp:
    layers x neurons). The vision tower and everything else are copied unchanged."""
    from safetensors import safe_open
    from safetensors.torch import save_file
    L = imp.shape[0]
    kept = [i for i in range(L) if i not in dropped]
    remap = {old: new for new, old in enumerate(kept)}
    neurons = {i: torch.sort(torch.topk(imp[i], ffn).indices).values for i in kept}
    print("dropping layers", dropped, "of", L, "; MLP width", imp.shape[1], "->", ffn, flush=True)

    os.makedirs(out, exist_ok=True)
    cfg = json.load(open(os.path.join(base, "config.json")))
    tc = text_config(cfg)
    types = tc.get("layer_types")
    if types:
        tc["layer_types"] = [types[i] for i in kept]
    tc["num_hidden_layers"] = len(kept)
    tc["intermediate_size"] = ffn
    json.dump(cfg, open(os.path.join(out, "config.json"), "w"), indent=2)

    pat = re.compile(r"^(model\.language_model\.layers\.)(\d+)\.(.*)$")
    tensors, mtp_idx, n_params = {}, {}, 0
    for fn in sorted(glob.glob(os.path.join(base, "*.safetensors"))):
        with safe_open(fn, "pt") as f:
            for k in f.keys():
                t = f.get_tensor(k)
                m = pat.match(k)
                if m:
                    i = int(m.group(2))
                    if i not in remap:
                        continue
                    rest = m.group(3)
                    idx = neurons[i]
                    if rest in ("mlp.gate_proj.weight", "mlp.up_proj.weight"):
                        t = t[idx].contiguous()
                    elif rest == "mlp.down_proj.weight":
                        t = t[:, idx].contiguous()
                    k = f"{m.group(1)}{remap[i]}.{rest}"
                elif k.startswith("mtp.") and ".mlp." in k:
                    # the MTP head's MLP: no activations measured, so keep the neurons with the biggest weights
                    pre = k.rsplit(".mlp.", 1)[0] + ".mlp."
                    if pre not in mtp_idx:
                        g = f.get_tensor(pre + "gate_proj.weight").float().norm(dim=1)
                        u = f.get_tensor(pre + "up_proj.weight").float().norm(dim=1)
                        d = f.get_tensor(pre + "down_proj.weight").float().norm(dim=0)
                        mtp_idx[pre] = torch.sort(torch.topk(g * u * d, ffn).indices).values
                    idx = mtp_idx[pre]
                    t = t[:, idx].contiguous() if k.endswith("down_proj.weight") else t[idx].contiguous()
                tensors[k] = t
                if k.startswith("model.language_model."):
                    n_params += t.numel()
    save_file(tensors, os.path.join(out, "model.safetensors"), metadata={"format": "pt"})
    for f in os.listdir(base):
        src = os.path.join(base, f)
        if os.path.isfile(src) and not f.endswith(".safetensors") and f not in ("config.json", "model.safetensors.index.json"):
            shutil.copy(src, os.path.join(out, f))
    json.dump({"dropped_layers": dropped, "ffn": ffn, "language_model_parameters": n_params},
              open(os.path.join(out, "prune.json"), "w"), indent=1)
    print(f"language model: {n_params:,} parameters -> {out}", flush=True)
    return n_params


def answer_loss(model_dir, calib, n=64, max_len=640, seed=1):
    torch.set_num_threads(os.cpu_count())
    tok, model, lm = load(model_dir)
    W = lm.embed_tokens.weight
    tot, cnt = 0.0, 0
    with torch.no_grad():
        for p, a in calib_texts(calib, n, seed=seed):
            pi = tok(p, add_special_tokens=False)["input_ids"]
            ai = tok(a, add_special_tokens=False)["input_ids"]
            ids = torch.tensor([(pi + ai)[:max_len]])
            na = ids.shape[1] - len(pi)
            if na < 1:
                continue
            h = lm(input_ids=ids, use_cache=False).last_hidden_state[0, len(pi) - 1:-1]
            lp = torch.log_softmax((h.float() @ W.float().T), -1)
            tot -= float(lp.gather(1, ids[0, len(pi):, None]).sum())
            cnt += na
    print(f"{model_dir}: answer loss {tot / cnt:.4f} per token over {cnt:,} tokens")
    return tot / cnt


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["analyse", "cut", "loss"])
    ap.add_argument("args", nargs="+")
    ap.add_argument("--drop", type=int, default=4)
    ap.add_argument("--ffn", type=int, default=6144)
    ap.add_argument("--n", type=int, default=64)
    a = ap.parse_args()
    if a.cmd == "analyse":
        analyse(*a.args)
    elif a.cmd == "cut":
        cut(*a.args, drop=a.drop, ffn=a.ffn)
    else:
        answer_loss(a.args[0], a.args[1], n=a.n)


if __name__ == "__main__":
    main()
