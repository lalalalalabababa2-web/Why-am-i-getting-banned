"""Grows Bit by copying a block of its language-model layers (block expansion, as in LLaMA Pro).

The copies go right after the block they copy, keeping the conv / attention pattern. Each copy's two output norms
(post_operator_norm and post_ffn_norm, which scale what a layer adds to the residual stream) start at zero, so a new
layer adds nothing at first and the bigger model answers exactly like the original. Training then teaches only the
new layers (bit_vision_heal.py with HEAL_FULL_LAYERS), so nothing the model already knows is overwritten.

    python3 bit_upscale.py expand SRC_DIR DST_DIR FIRST LAST [LAYERS_SAFETENSORS]
                                         copies layers FIRST..LAST (inclusive) after LAST; with trained layers given,
                                         puts them in at the same time (one write, so it needs half the disk space)
    python3 bit_upscale.py apply MODEL_DIR LAYERS_SAFETENSORS  puts trained layers back into the model, in place
    python3 bit_upscale.py same SRC_DIR DST_DIR                checks both answer alike (next-token logits)
"""
import json
import os
import re
import sys

PFX = "model.language_model.layers."
RENAME = {".self_attn.g_proj.": ".self_attn.gate_proj."}


def expand(src, dst, first, last, layers=None):
    from safetensors import safe_open
    from safetensors.torch import save_file
    n = last - first + 1
    os.makedirs(dst, exist_ok=True)
    for f in os.listdir(src):
        if f == "config.json" or f.endswith(".safetensors") or f.startswith("."):
            continue
        p = os.path.join(dst, f)
        if not os.path.exists(p):
            os.symlink(os.path.realpath(os.path.join(src, f)), p)
    cfg = json.load(open(os.path.join(src, "config.json")))
    t = cfg.get("text_config", cfg)
    lt = t["layer_types"]
    t["layer_types"] = lt[:last + 1] + lt[first:last + 1] + lt[last + 1:]
    t["num_hidden_layers"] += n
    json.dump(cfg, open(os.path.join(dst, "config.json"), "w"), indent=2)
    sd = {}
    with safe_open(os.path.join(src, "model.safetensors"), "pt") as sf:
        meta = sf.metadata()
        for k in sf.keys():
            m = re.match(re.escape(PFX) + r"(\d+)\.(.+)", k)
            if not m:
                sd[k] = sf.get_tensor(k)
                continue
            i, rest = int(m[1]), m[2]
            w = sf.get_tensor(k)
            sd[f"{PFX}{i if i <= last else i + n}.{rest}"] = w
            if first <= i <= last:                               # the copy, n layers further on
                c = w.clone()
                if rest in ("post_operator_norm.weight", "post_ffn_norm.weight"):
                    c.zero_()
                sd[f"{PFX}{i + n}.{rest}"] = c
    if layers:
        put(sd, layers)
    save_file(sd, os.path.join(dst, "model.safetensors"), metadata=meta)
    total = sum(v.numel() for v in sd.values())
    print(f"{t['num_hidden_layers']} layers (new: {last + 1}..{last + n}), {total:,} parameters -> {dst}")


def put(sd, layers_path):
    from safetensors.torch import load_file
    new = load_file(layers_path)
    for k, v in new.items():
        if k not in sd:                  # transformers' name for a weight that the file stores under another name
            for a, b in RENAME.items():
                k = k.replace(a, b)
        if k not in sd or sd[k].shape != v.shape:
            raise RuntimeError(f"{k} not in the model, or another shape")
        sd[k] = v.to(sd[k].dtype).contiguous()
    print(f"{len(new)} tensors from {layers_path} put in")


def apply(model_dir, layers_path):
    from safetensors import safe_open
    from safetensors.torch import save_file
    p = os.path.join(model_dir, "model.safetensors")
    sd = {}
    with safe_open(p, "pt") as sf:
        meta = sf.metadata()
        for k in sf.keys():
            sd[k] = sf.get_tensor(k).clone()   # a copy in memory, not a view of the file
    put(sd, layers_path)
    os.remove(p)                 # all of it is in memory now; frees the disk space the new file needs
    save_file(sd, p, metadata=meta)
    print(f"-> {model_dir}")


def same(a, b):
    import torch
    from transformers import AutoModelForImageTextToText, AutoTokenizer
    tok = AutoTokenizer.from_pretrained(a)
    ids = tok("Q: What is the capital of France?\nA: The capital of France is", return_tensors="pt")["input_ids"]
    outs = []
    for p in (a, b):
        m = AutoModelForImageTextToText.from_pretrained(p, dtype=torch.bfloat16).eval()
        with torch.no_grad():
            outs.append(m(input_ids=ids).logits[0, -1].float())
        del m
    d = (outs[0] - outs[1]).abs().max().item()
    print(f"largest logit difference {d:.4f}; top token {tok.decode(outs[0].argmax())!r} vs {tok.decode(outs[1].argmax())!r}")


if __name__ == "__main__":
    if sys.argv[1] == "expand":
        expand(sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5]), sys.argv[6] if len(sys.argv) > 6 else None)
    elif sys.argv[1] == "apply":
        apply(sys.argv[2], sys.argv[3])
    else:
        same(sys.argv[2], sys.argv[3])
