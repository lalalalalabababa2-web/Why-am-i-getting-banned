"""Python coding examples for Bit from NVIDIA's OpenCodeInstruct (CC BY 4.0, 2025), with everything that resembles a
coding test removed.

OpenCodeInstruct pairs a programming task with a solution and about ten unit tests the solution was run against.
Only the cleanest are kept: every unit test passed, an LLM judge gave full marks on all its criteria, the solution is a
single Python code block (with its docstring and an optional short explanation after it), and the task is short
enough for a phone-sized model to learn from (task under 1,500 characters, answer under 2,500).

To keep HumanEval and MBPP fair tests, a task is dropped when its function has the same name as a HumanEval or MBPP
function, or when the task or its code shares any run of 10 words (code split into words and symbols) with a
HumanEval prompt or solution, or with an MBPP problem or solution (all of MBPP's splits).

    python3 bit_code_data.py OUT_JSONL [N] [SHARDS]      N examples (2000) from the first SHARDS shards (1)
"""
import json
import random
import re
import sys

TOK = re.compile(r"[A-Za-z_][A-Za-z0-9_]*|\d+|[^\sA-Za-z0-9_]")


def toks(s):
    return TOK.findall(s.lower())


def grams(s, n=10):
    t = toks(s)
    return {" ".join(t[i:i + n]) for i in range(len(t) - n + 1)}


def tests():
    """The function names and 10-word runs of HumanEval and MBPP."""
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    names, gs = set(), set()
    he = pq.read_table(hf_hub_download("openai/openai_humaneval", "openai_humaneval/test-00000-of-00001.parquet",
                                       repo_type="dataset")).to_pylist()
    for r in he:
        names.add(r["entry_point"].lower())
        gs |= grams(r["prompt"]) | grams(r["canonical_solution"])
    for split in ("train", "test", "validation", "prompt"):
        mb = pq.read_table(hf_hub_download("google-research-datasets/mbpp", f"full/{split}-00000-of-00001.parquet",
                                           repo_type="dataset")).to_pylist()
        for r in mb:
            names |= {n.lower() for n in re.findall(r"def\s+(\w+)\s*\(", r["code"])}
            gs |= grams(r["text"]) | grams(r["code"])
    return names, gs


def clean(r):
    if r["average_test_score"] != 1.0 or len(r["input"]) > 1500 or len(r["output"]) > 2500:
        return False
    try:
        j = json.loads(r["llm_judgement"])
        if any(v.get("score") != 5 for v in j.values() if isinstance(v, dict)):
            return False
    except (ValueError, AttributeError):
        return False
    o = r["output"].strip()
    return o.startswith("```python\n") and o.count("```") == 2 and "def " in o


def build(out, n=2000, shards=1):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    names, gs = tests()
    print(f"{len(names)} test function names, {len(gs)} test 10-word runs")
    keep, dropped = [], 0
    for s in range(shards):
        p = hf_hub_download("nvidia/OpenCodeInstruct", f"data/train-{s:05d}-of-00050.parquet", repo_type="dataset")
        f = pq.ParquetFile(p)
        for g in range(f.num_row_groups):
            for r in f.read_row_group(g, columns=["input", "output", "llm_judgement", "average_test_score",
                                                  "domain"]).to_pylist():
                if not clean(r):
                    continue
                fn = {x.lower() for x in re.findall(r"def\s+(\w+)\s*\(", r["output"])}
                if fn & names or (grams(r["input"]) | grams(r["output"])) & gs:
                    dropped += 1
                    continue
                keep.append({"q": r["input"].strip(), "a": r["output"].strip()})
    print(f"{len(keep)} clean examples, {dropped} left out as close to HumanEval or MBPP")
    random.Random(5).shuffle(keep)
    with open(out, "w", encoding="utf-8") as f:
        for r in keep[:n]:
            f.write(json.dumps({"kind": "easy", "src": "opencodeinstruct", "q": r["q"],
                                "a": "<think></think>" + r["a"]}, ensure_ascii=False) + "\n")
    print(f"{min(n, len(keep))} -> {out}")


if __name__ == "__main__":
    build(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 2000, int(sys.argv[3]) if len(sys.argv) > 3 else 1)
