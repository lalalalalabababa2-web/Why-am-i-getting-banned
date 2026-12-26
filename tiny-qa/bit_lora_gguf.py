"""A Bit 4B LoRA (bit_grpo_kaggle.py / bit_distill_kaggle.py format) as a llama.cpp adapter, for --lora on 1216's GGUF:
the training switched on over 1216 instead of merged into it, and blends tried by changing scales.

    PYTHONPATH=third_party/llama.cpp/gguf-py python3 bit_lora_gguf.py LORA.safetensors OUT.gguf

The value heads are put in ggml's order (conversion/qwen.py, _LinearAttentionVReorderBase), and the qkv and gate parts,
one tensor in the GGUF, become one pair of twice the rank. alpha/rank is folded into B (alpha 0: used as is)."""
import re
import sys

import torch
from safetensors import safe_open

import gguf

KH, VH, KD, VD = 16, 32, 128, 128        # Qwen3.5-4B: key heads, value heads and their sizes
NAMES = {"mlp.gate_proj": "ffn_gate", "mlp.up_proj": "ffn_up", "mlp.down_proj": "ffn_down", "self_attn.q_proj": "attn_q",
         "self_attn.k_proj": "attn_k", "self_attn.v_proj": "attn_v", "self_attn.o_proj": "attn_output",
         "linear_attn.out_proj": "ssm_out"}


def tiled(x):
    """The first dimension's value heads, grouped by key head -> tiled."""
    return x.reshape(KH, VH // KH, VD, -1).permute(1, 0, 2, 3).reshape(x.shape)


def main(src, out):
    with safe_open(src, "pt") as f:
        meta = f.metadata() or {}
        t = {k: f.get_tensor(k).float() for k in f.keys()}
    scale = float(meta.get("alpha", 32)) / float(meta.get("rank", 16))
    w = gguf.GGUFWriter(out, "qwen35")
    w.add_type(gguf.GGUFType.ADAPTER)
    w.add_string(gguf.Keys.Adapter.TYPE, "lora")
    w.add_float32(gguf.Keys.Adapter.LORA_ALPHA, 0.0)
    n = 0
    for m in sorted({k[:-7] for k in t}):
        layer, part = re.fullmatch(r"model\.language_model\.layers\.(\d+)\.(.+)", m).groups()
        a, b = t[m + ".lora_a"], t[m + ".lora_b"] * scale
        if part == "linear_attn.in_proj_z":
            continue
        if part == "linear_attn.in_proj_qkv":
            z = m[:-3] + "z"
            az, bz = t[z + ".lora_a"], t[z + ".lora_b"] * scale
            q = 2 * KH * KD
            b = torch.cat([b[:q], tiled(b[q:])])
            a, b, name = torch.cat([a, az]), torch.block_diag(b, tiled(bz)), "attn_qkv_gate"
            n += 1
        else:
            name = NAMES[part]
            if part == "linear_attn.out_proj":
                a = tiled(a.T).T
        for s, x in (("lora_a", a), ("lora_b", b)):
            w.add_tensor(f"blk.{layer}.{name}.weight.{s}", x.half().contiguous().numpy())
        n += 1
    assert 2 * n == len(t), (n, len(t))
    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(out, n, "modules")


if __name__ == "__main__":
    main(*sys.argv[1:])
