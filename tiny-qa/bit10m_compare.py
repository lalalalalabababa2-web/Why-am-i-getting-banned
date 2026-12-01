#!/usr/bin/env python3
"""
Head-to-head: Bit 10M against public small models on the same held-out questions.

Only topics with one right answer are used (translations both ways, maths in English and
Spanish, capitals, opposites), and scoring is lenient so chatty models are not punished for
wording: an answer counts if the expected word or number appears in its first line, ignoring
case, accents and punctuation.

    python3 bit10m_compare.py --work DIR [--per-topic 40]

Needs transformers and the models in the Hugging Face cache.
"""
import argparse
import json
import os
import random
import re
import sys
import time
import unicodedata

import torch

HERE = os.path.dirname(os.path.abspath(__file__))
TOPICS = ["english to spanish", "spanish to english", "addition", "subtraction", "multiplication",
          "spanish maths", "capitals", "opposites"]


def norm(s):
    s = unicodedata.normalize("NFD", s.lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"[^a-z0-9 ]+", " ", s)


def right(answer, expected):
    first = next((l for l in answer.strip().splitlines() if l.strip()), "")
    return re.search(r"\b" + re.escape(norm(expected).strip()) + r"\b", norm(first)) is not None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True)
    ap.add_argument("--per-topic", type=int, default=40)
    ap.add_argument("--threads", type=int, default=4)
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    rows = [json.loads(l) for l in open(os.path.join(args.work, "test.jsonl"), encoding="utf-8")]
    rng = random.Random(7)
    qs = []
    for t in TOPICS:
        rs = [r for r in rows if r["cat"] == t]
        qs += rng.sample(rs, min(args.per_topic, len(rs)))

    sys.path.insert(0, HERE)
    import bit10m
    tok = bit10m.load_tokenizer(args.work)
    bit, _ = bit10m.load_model(args.work)
    from transformers import AutoModelForCausalLM, AutoTokenizer

    def smol():
        name = "HuggingFaceTB/SmolLM2-135M-Instruct"
        t = AutoTokenizer.from_pretrained(name)
        m = AutoModelForCausalLM.from_pretrained(name).eval()
        def ask(q):
            ids = t.apply_chat_template([{"role": "user", "content": q}], add_generation_prompt=True,
                                        return_tensors="pt", return_dict=True)["input_ids"]
            out = m.generate(ids, max_new_tokens=32, do_sample=False)
            return t.decode(out[0, ids.shape[1]:], skip_special_tokens=True)
        return name, sum(p.numel() for p in m.parameters()), ask

    def tinystories():
        name = "roneneldan/TinyStories-8M"
        t = AutoTokenizer.from_pretrained("EleutherAI/gpt-neo-125m")
        m = AutoModelForCausalLM.from_pretrained(name).eval()
        def ask(q):
            ids = t(f"Question: {q}\nAnswer:", return_tensors="pt").input_ids
            out = m.generate(ids, max_new_tokens=16, do_sample=False, pad_token_id=t.eos_token_id)
            return t.decode(out[0, ids.shape[1]:], skip_special_tokens=True)
        return name, sum(p.numel() for p in m.parameters()), ask

    contenders = [("Bit 10M (this one)", sum(p.numel() for p in bit.parameters()),
                   lambda q: bit10m.answer(bit, tok, q)[0])]
    for make in (tinystories, smol):
        contenders.append(make())

    results = {}
    examples = {}
    for name, n, ask in contenders:
        t0 = time.time()
        score = {t: [0, 0] for t in TOPICS}
        with torch.no_grad():
            for r in qs:
                a = ask(r["q"])
                score[r["cat"]][0] += right(a, r["a"])
                score[r["cat"]][1] += 1
                examples.setdefault(r["q"], {"expected": r["a"]})[name] = a.strip().splitlines()[0] if a.strip() else ""
        results[name] = {"params": n, "score": score, "seconds": round(time.time() - t0)}
        tot = sum(s[0] for s in score.values())
        print(f"{name:<40}{n:>13,} params  {tot}/{len(qs)} = {100 * tot / len(qs):.1f}%  ({time.time() - t0:.0f}s)", flush=True)
    print()
    print(f"{'topic':<22}" + "".join(f"{n.split()[0][:14]:>16}" for n, _, _ in contenders))
    for t in TOPICS:
        print(f"{t:<22}" + "".join(f"{results[n]['score'][t][0]:>9}/{results[n]['score'][t][1]:<6}" for n, _, _ in contenders))
    json.dump({"results": results, "examples": examples}, open(os.path.join(args.work, "compare.json"), "w"),
              ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
