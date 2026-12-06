"""Blend a vision model's language weights toward a text model with the same architecture and vocabulary.

Liquid Fusion VL 2B's language model has exactly LFM3-1.7B's shapes, tokenizer and chat template, but scores far
lower on knowledge tests (MMLU 43 vs 53, ARC-Easy 48 vs 75). This writes, for every language-model tensor,

    W = (1 - a) * W_base + a * W_donor

and keeps the base's vision tower and projector untouched, so the result still sees pictures. A list of
[regex, alpha] rules can give some tensors another alpha (first match wins).

    MERGE_BASE   vision model, HF repo or folder        (default adriandj3/Liquid-Fusion-VL-2B)
    MERGE_DONOR  text model, HF repo or folder          (default LiquidAI/LFM3-1.7B)
    MERGE_ALPHAS comma list, one output per alpha       (default 0.5)
    MERGE_RULES  JSON [[regex, alpha], ...]             (default none)
    MERGE_RECIPE JSON file {"alpha": a, "rules": [...]}  (defaults for the two above)
    MERGE_OUT    output folder; with several alphas, MERGE_OUT/a<alpha*100>
    MERGE_TMP    download folder                        (default /tmp/merge)

Only weights, JSON, the chat template and tokenizer files are downloaded or copied, with every auto_map entry
removed, so neither repo's own Python code is ever fetched or run.
"""
import json
import os
import re
import shutil
import sys

TMP = os.environ.get("MERGE_TMP", "/tmp/merge")
KEEP = ("*.json", "*.jinja", "*.safetensors", "*.txt", "*.model", "LICENSE")


def fetch(src):
    if os.path.isdir(src):
        return src
    from huggingface_hub import snapshot_download
    return snapshot_download(src, local_dir=os.path.join(TMP, src.replace("/", "_")), allow_patterns=list(KEEP))


def strip_auto_map(d):
    if isinstance(d, dict):
        return {k: strip_auto_map(v) for k, v in d.items() if k != "auto_map"}
    return [strip_auto_map(v) for v in d] if isinstance(d, list) else d


def donor_index(donor_dir):
    """Every donor tensor name -> the safetensors file holding it."""
    idx = os.path.join(donor_dir, "model.safetensors.index.json")
    if os.path.isfile(idx):
        return {k: os.path.join(donor_dir, f) for k, f in json.load(open(idx))["weight_map"].items()}
    from safetensors import safe_open
    out = {}
    for f in sorted(os.listdir(donor_dir)):
        if f.endswith(".safetensors"):
            with safe_open(os.path.join(donor_dir, f), "pt") as sf:
                out.update({k: os.path.join(donor_dir, f) for k in sf.keys()})
    return out


def donor_name(key, names):
    """The donor's name for a base language-model tensor: model.language_model.X -> model.X (or X, or the same)."""
    for cand in (key.replace("model.language_model.", "model.", 1), key.replace("language_model.", "", 1),
                 key.replace("model.language_model.", "", 1), key):
        if cand in names and "language_model" in key:
            return cand
    return None


def merge(base_dir, donor_dir, out_dir, alpha, rules=()):
    import torch
    from safetensors import safe_open
    from safetensors.torch import save_file
    rules = [(re.compile(p), float(a)) for p, a in rules]
    where = donor_index(donor_dir)
    handles = {}
    os.makedirs(out_dir, exist_ok=True)
    stats = {"blended": 0, "kept": 0, "alphas": {}}
    for f in sorted(os.listdir(base_dir)):
        src, dst = os.path.join(base_dir, f), os.path.join(out_dir, f)
        if not os.path.isfile(src) or f.startswith(".") or not f.endswith(tuple(k.lstrip("*") for k in KEEP)):
            continue                             # no .py files, no GGUFs or other extras
        if f.endswith(".safetensors"):
            out = {}
            with safe_open(src, "pt") as sf:
                meta = sf.metadata() or {}
                for k in sf.keys():
                    w = sf.get_tensor(k)
                    d = donor_name(k, where)
                    if d is None:
                        out[k] = w
                        stats["kept"] += 1
                        continue
                    a = next((ra for rx, ra in rules if rx.search(k)), alpha)
                    if where[d] not in handles:
                        handles[where[d]] = safe_open(where[d], "pt")
                    v = handles[where[d]].get_tensor(d)
                    if v.shape != w.shape:
                        raise RuntimeError(f"{k}: base {tuple(w.shape)} vs donor {d} {tuple(v.shape)}")
                    out[k] = ((1 - a) * w.double() + a * v.double()).to(w.dtype).contiguous()
                    stats["blended"] += 1
                    stats["alphas"][str(a)] = stats["alphas"].get(str(a), 0) + 1
            save_file(out, dst, metadata={**meta, "format": "pt"})
        elif f.endswith(".json"):
            json.dump(strip_auto_map(json.load(open(src, encoding="utf-8"))), open(dst, "w", encoding="utf-8"),
                      ensure_ascii=False, indent=1)
        else:
            shutil.copy(src, dst)
    n_lm = sum(1 for k in where if "vision" not in k and "multi_modal" not in k)
    if stats["blended"] != n_lm:
        raise RuntimeError(f"blended {stats['blended']} tensors but the donor has {n_lm}")
    json.dump({"alpha": alpha, "rules": [[r.pattern, a] for r, a in rules], **stats},
              open(os.path.join(out_dir, "merge.json"), "w"), indent=1)
    return stats


def main():
    base = fetch(os.environ.get("MERGE_BASE", "adriandj3/Liquid-Fusion-VL-2B"))
    donor = fetch(os.environ.get("MERGE_DONOR", "LiquidAI/LFM3-1.7B"))
    recipe = json.load(open(os.environ["MERGE_RECIPE"])) if os.environ.get("MERGE_RECIPE") else {}
    alphas = [float(a) for a in os.environ.get("MERGE_ALPHAS", str(recipe.get("alpha", 0.5))).split(",")]
    rules = json.loads(os.environ["MERGE_RULES"]) if os.environ.get("MERGE_RULES") else recipe.get("rules", [])
    out = os.environ.get("MERGE_OUT", os.path.join(TMP, "out"))
    for a in alphas:
        dst = out if len(alphas) == 1 else os.path.join(out, f"a{round(a * 100)}")
        st = merge(base, donor, dst, a, rules)
        print(f"alpha {a}: {st['blended']} language tensors blended, {st['kept']} vision/projector kept -> {dst}",
              flush=True)


if __name__ == "__main__":
    sys.exit(main())
