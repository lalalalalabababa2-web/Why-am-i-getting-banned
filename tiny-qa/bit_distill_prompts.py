"""Prompts for the distillation run (bit_distill_kaggle.py): Bit answers them, Qwen4-35B-A3B scores every token.

    python3 -I bit_distill_prompts.py OUT.jsonl

Training splits only, decontaminated against the check sets exactly as bit_cpu_sft_data.tasks() does (a different
seed from the RL round, so mostly other prompts):
  maths      GSM8K train
  code       MBPP train/validation/prompt
  grammar    CoEdIT train corrections
  translate  Tatoeba train, English to and from 8 languages
  claims     ARC "<answer>, right?"
  chat       Dolly 15k (CC BY-SA 3.0): brainstorming, creative writing, classification, and summarising, extracting or
             answering from a given text. Not its open questions: a teacher that knows far more facts would teach Bit
             to guess where it should say "I don't know" (Natural Questions is left out for the same reason).
             Prompts about the assistant itself (who are you, your name, AI, ...) are dropped: the teacher would
             answer them as Qwen.
Each line: {"kind", "msgs", "max_tokens"}.
"""
import json
import os
import random
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_cpu_sft_data as D  # noqa: E402

L = D.L
SIZES = {"maths": 700, "code": 400, "grammar": 400, "translate": 192, "claims": 250, "facts": 0}
CHAT = 500
MAXTOK = {"maths": 512, "code": 512, "grammar": 160, "translate": 128, "claims": 160, "chat": 512}
SELF = re.compile(r"\b(who are you|are you|your name|yourself|you are|chat ?bot|language model|assistant|qwen|bit\b|"
                  r"ai\b|artificial intelligence)", re.I)


def chat_prompts(rnd, n):
    rows = L.ds_jsonl("databricks/databricks-dolly-15k", "databricks-dolly-15k.jsonl")
    keep = {"brainstorming", "creative_writing", "classification", "summarization", "information_extraction",
            "closed_qa"}
    out = []
    for r in rows:
        if r["category"] not in keep or SELF.search(r["instruction"]) or SELF.search(r.get("context") or ""):
            continue
        q = r["instruction"].strip() + (f"\n\n{r['context'].strip()}" if (r.get("context") or "").strip() else "")
        if 10 < len(q) < 2500:
            out.append({"kind": "chat", "msgs": [{"role": "user", "content": q}]})
    rnd.shuffle(out)
    return out[:n]


def main(out_path):
    T = D.tasks(seed=31, sizes=SIZES)
    rows = [{"kind": k, "msgs": t["msgs"]} for k in ("maths", "code", "grammar", "translate", "claims") for t in T[k]]
    rows += chat_prompts(random.Random(31), CHAT)
    for r in rows:
        r["max_tokens"] = MAXTOK[r["kind"]]
    random.Random(32).shuffle(rows)
    with open(out_path, "w") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    print({k: sum(r["kind"] == k for r in rows) for k in MAXTOK}, "->", out_path)


if __name__ == "__main__":
    main(sys.argv[1])
