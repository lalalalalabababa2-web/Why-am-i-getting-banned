"""Merge a Bit LoRA into a Hugging Face model folder, in place.

    python bit_lora_merge.py MODEL_DIR LORA.safetensors [STRENGTH]

The LoRA is one the Bit scripts save (bit_grpo_kaggle.py's lora_grpo.safetensors, the sessions' identity LoRAs):
tensors <module>.lora_a (rank x in) and <module>.lora_b (out x rank), with "rank" and "alpha" in the file's
metadata. Every <module>.weight becomes

    W + STRENGTH * alpha / rank * (B @ A)

worked out in fp32 and stored back in the weight's own dtype. STRENGTH 1 is the LoRA as trained; 0.5 is the
"half" that the GRPO checks also score.

The weights are changed inside the folder's own .safetensors files, byte for byte where each tensor lies (same
dtype, same size), so no second copy of the model is needed: download a fresh copy of the model first, as the
folder's weights are no longer the original ones afterwards. merge.json in the folder records what was merged.
"""
import json
import os
import struct
import sys

import torch
from safetensors import safe_open
from safetensors.torch import load_file

DTYPES = {"BF16": torch.bfloat16, "F16": torch.float16, "F32": torch.float32}


def lora_info(path):
    with safe_open(path, "pt") as f:
        meta = f.metadata() or {}
    rank, alpha = float(meta.get("rank", 16)), float(meta.get("alpha", 32))
    return rank, alpha


def merge(model_dir, lora_path, strength=1.0):
    lo = load_file(lora_path)
    rank, alpha = lora_info(lora_path)
    scale = strength * alpha / rank
    todo = {n[:-len(".lora_a")] + ".weight" for n in lo if n.endswith(".lora_a")}
    done = set()
    for f in sorted(os.listdir(model_dir)):
        if not f.endswith(".safetensors"):
            continue
        path = os.path.join(model_dir, f)
        with open(path, "r+b") as fh:
            n = struct.unpack("<Q", fh.read(8))[0]
            header = json.loads(fh.read(n))
            base = 8 + n
            for key, info in header.items():
                if key == "__metadata__" or key not in todo:
                    continue
                if info["dtype"] not in DTYPES:
                    raise RuntimeError(f"{key}: dtype {info['dtype']} not handled")
                start, end = info["data_offsets"]
                fh.seek(base + start)
                raw = bytearray(fh.read(end - start))
                w = torch.frombuffer(raw, dtype=DTYPES[info["dtype"]]).reshape(info["shape"])
                m = key[:-len(".weight")]
                delta = scale * (lo[m + ".lora_b"].float() @ lo[m + ".lora_a"].float())
                if tuple(delta.shape) != tuple(w.shape):
                    raise RuntimeError(f"{key}: weight {tuple(w.shape)} vs LoRA {tuple(delta.shape)}")
                new = (w.float() + delta).to(w.dtype).contiguous()
                fh.seek(base + start)
                fh.write(new.view(torch.uint8).numpy().tobytes())
                done.add(key)
    missing = todo - done
    if missing:
        raise RuntimeError(f"{len(missing)} LoRA modules have no weight in {model_dir}, e.g. {sorted(missing)[:3]}")
    rec = {"lora": os.path.basename(lora_path), "strength": strength, "rank": rank, "alpha": alpha,
           "scale": scale, "modules": len(done)}
    p = os.path.join(model_dir, "merge.json")
    prev = json.load(open(p)) if os.path.exists(p) else []
    json.dump((prev if isinstance(prev, list) else [prev]) + [rec], open(p, "w"), indent=1)
    return rec


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    r = merge(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 1.0)
    print(f"merged {r['modules']} modules at strength {r['strength']} (scale {r['scale']:g}) into {sys.argv[1]}")
