"""Coding problems with tests for Bit's RL rounds (GRPO_CODE of bit_grpo_kaggle.py), from NVIDIA's OpenCodeInstruct (CC BY 4.0).

Kept: one function, at least 6 one-line tests, the listed solution passes every one of them here too, and a function that
returns nothing passes at most a third. Dropped: anything that resembles HumanEval or MBPP (bit_code_data.py's check: a function
of the same name or any run of 10 words), or a problem of DEV_JSON (the practice questions Bit is checked with).
Half of the prompts state the problem with two of the tests, half show the function to complete; all tests count for the score.
The code runs without network, as nobody, with little memory and time.

    python3 -I bit_rl_code.py SHARD.parquet[,SHARD.parquet..] DEV_JSON OUT_JSONL [N]

Lines: {"kind": "code", "msgs": [..], "tests": [..], "setup": "", "id"}"""
import ast
import json
import os
import random
import re
import resource
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bit_code_data import grams, tests as known_tests       # noqa: E402

BOX = ["unshare", "-n", "setpriv", "--reuid=65534", "--regid=65534", "--clear-groups"] if os.geteuid() == 0 else []


def limits():
    resource.setrlimit(resource.RLIMIT_AS, (1 << 30, 1 << 30))
    resource.setrlimit(resource.RLIMIT_CPU, (10, 10))
    resource.setrlimit(resource.RLIMIT_FSIZE, (1 << 20, 1 << 20))


def passed(code, tests):
    """How many of the tests pass, counted the way the RL script counts them."""
    body = "".join(f"try:\n    {x}\n    _passed += 1\nexcept BaseException:\n    pass\n" for x in tests)
    with tempfile.TemporaryDirectory() as d:
        os.chmod(d, 0o755)
        open(d + "/p.py", "w").write(f"{code}\n\n_passed = 0\n{body}print('PASSED', _passed)\n")
        try:
            r = subprocess.run([*BOX, sys.executable, "-I", d + "/p.py"], cwd=d, capture_output=True, text=True, timeout=12,
                               stdin=subprocess.DEVNULL, preexec_fn=limits)
        except (subprocess.TimeoutExpired, UnicodeDecodeError):
            return 0
    m = re.findall(r"^PASSED (\d+)$", r.stdout, re.M)
    return int(m[-1]) if m else 0


def problem(r):
    """The candidate problem of a row, or None."""
    if float(r["average_test_score"]) != 1.0 or not 60 < len(r["input"]) < 1200 or len(r["output"]) > 2500:
        return
    try:
        if any(v.get("score", 0) < 4 for v in json.loads(r["llm_judgement"]).values() if isinstance(v, dict)):
            return
        m = re.match(r"```python\n(.*?)```", r["output"].strip() + "\n```", re.S)
        code = m.group(1).strip()
        tree = ast.parse(code)
    except (ValueError, AttributeError, SyntaxError, RecursionError):
        return
    fns = [n for n in tree.body if isinstance(n, ast.FunctionDef)]
    if any(isinstance(n, ast.ClassDef) for n in tree.body) or not fns or re.search(r"\b(open|input|requests|urllib|socket|random|time|datetime|os|sys)\b\.?\(?", code):
        return
    tests = r["unit_tests"] if isinstance(r["unit_tests"], list) else json.loads(r["unit_tests"])
    tests = [t.strip() for t in tests if t.strip().startswith("assert ") and "\n" not in t.strip() and len(t) < 300]
    fn = next((f for f in fns if len(tests) >= 6 and all(re.search(rf"\b{re.escape(f.name)}\(", t) for t in tests)), None)
    if fn is None or not fn.args.args:
        return
    body = [x for x in fn.body if not (isinstance(x, ast.Expr) and isinstance(x.value, ast.Constant))]
    size = sum(isinstance(x, ast.stmt) for b in body for x in ast.walk(b))
    if size < 4:                                                  # a one-liner: Bit always gets those
        return
    head = "\n".join(code.splitlines()[fn.lineno - 1:body[0].lineno - 1]).split('"""')[0].split("'''")[0].rstrip()
    return {"id": r["id"], "q": r["input"].strip(), "code": code, "fn": fn.name, "head": head, "tests": tests, "size": size}


def build(shard, dev, out, n):
    import pyarrow.parquet as pq
    names, gs = known_tests()
    for v in json.load(open(dev)).values():
        for t in v:
            gs |= grams(t["msgs"][-1]["content"] if isinstance(t["msgs"][-1]["content"], str) else "")
    keep, seen, near = [], set(), 0
    cols = ["id", "input", "output", "llm_judgement", "unit_tests", "average_test_score"]
    for b in (b for s in shard.split(",") for b in pq.ParquetFile(s).iter_batches(4000, columns=cols)):
        for r in b.to_pylist():
            p = problem(r)
            if not p or p["fn"].lower() in seen:
                continue
            if p["fn"].lower() in names or (grams(p["q"]) | grams(p["code"])) & gs:
                near += 1
                continue
            seen.add(p["fn"].lower())
            keep.append(p)
    print(f"{len(keep)} different problems, {near} left out as close to a test", flush=True)
    keep.sort(key=lambda p: -p["size"])                           # the longer ones first
    keep = keep[:int(n * 1.6)]

    def good(p):
        args = "*a, **k"
        return passed(p["code"], p["tests"]) == len(p["tests"]) and \
            passed(f"def {p['fn']}({args}):\n    return None", p["tests"]) <= len(p["tests"]) // 3
    with ThreadPoolExecutor(os.cpu_count()) as ex:
        ok = list(ex.map(good, keep))
    keep = [p for p, g in zip(keep, ok) if g][:n]
    print(f"{sum(ok)} of {len(ok)} have tests that hold here", flush=True)
    rnd = random.Random(11)
    rnd.shuffle(keep)
    with open(out, "w", encoding="utf-8") as f:
        for i, p in enumerate(keep):
            if i % 2 and len(p["q"]) < 700 and "```" not in p["q"] and '"""' not in p["q"] and p["head"].endswith(":"):
                doc = "\n    ".join(p["q"].splitlines())
                ask = f'Finish this Python function:\n```python\n{p["head"]}\n    """\n    {doc}\n    """\n```\nReply with the whole function in one ```python code block.'
            else:
                ask = f"{p['q']}\nYour code should pass these tests:\n" + "\n".join(p["tests"][:2]) + \
                    "\nReply with the Python function in one ```python code block."
            f.write(json.dumps({"kind": "code", "id": p["id"], "msgs": [{"role": "user", "content": ask}], "tests": p["tests"][:12], "setup": ""},
                               ensure_ascii=False) + "\n")
    print(len(keep), "->", out)


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]) if len(sys.argv) > 4 else 2000)
