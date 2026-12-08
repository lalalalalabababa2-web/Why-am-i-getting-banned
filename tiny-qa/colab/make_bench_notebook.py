import json, sys
REPO = "Jaydonpalmer/Bit-2B-Liquid-R5-Test"
md = lambda s: {"cell_type": "markdown", "metadata": {}, "source": s}
code = lambda s: {"cell_type": "code", "metadata": {}, "execution_count": None, "outputs": [], "source": s}
cells = [
md(f"""# Bit 2B Liquid — round 5 benchmark (Colab, free T4 GPU)

1. **Runtime → Change runtime type → T4 GPU → Save.**
2. **Runtime → Run all.** If Colab warns the notebook isn't from Google, tap **Run anyway** (it only downloads
   [`{REPO}`](https://huggingface.co/{REPO}), three public rival models and the public test sets).
3. Keep this tab open and on screen (and the phone charging) until the last cell prints the scoreboard, about 1.5–2 hours.
4. Screenshot the scoreboard.

Each test prints a line as soon as it finishes, so a screenshot of those lines is enough if Colab disconnects."""),
code("""import subprocess, torch
print(subprocess.run(["nvidia-smi", "-L"], capture_output=True, text=True).stdout or "NO GPU")
assert torch.cuda.is_available(), "No GPU: Runtime > Change runtime type > T4 GPU, then Run all again"
"""),
code(f"""!wget -q -O bench.py https://huggingface.co/{REPO}/resolve/main/bit_bench_kaggle.py && echo bench script ready
"""),
code(f"""# Bit round 5 on every test, plus coding (HumanEval): about 1.5 hours on a T4
import os, json
os.environ.update(BENCH_OUT="/content/bit", BENCH_TMP="/content/tmp", BENCH_THINK_BIT="1", BENCH_CODE="1",
                  BENCH_MODELS=json.dumps({{"Bit 2B Liquid r5": "{REPO}"}}),
                  BENCH_PLAN=json.dumps([["Bit 2B Liquid r5"]]))
os.environ.pop("BENCH_SKIP", None)
!python bench.py 2>&1 | grep --line-buffered -E "min\\]|Error|error"
"""),
code("""# The rivals on coding only (their other scores were measured before): about 20 minutes
import os, json
rivals = {"Liquid Fusion VL 2B": "adriandj3/Liquid-Fusion-VL-2B", "LFM3-1.7B": "LiquidAI/LFM3-1.7B",
          "Qwen3.5-2B": "Qwen/Qwen3.5-2B"}
os.environ.update(BENCH_OUT="/content/rivals", BENCH_CODE="1", BENCH_MODELS=json.dumps(rivals),
                  BENCH_PLAN=json.dumps([list(rivals)]),
                  BENCH_SKIP="mmlu,arc_challenge,arc_easy,hellaswag,winogrande,truthfulqa_mc1,gsm8k,ai2d,gsm8k_think")
!python bench.py 2>&1 | grep --line-buffered -E "min\\]|Error|error"
"""),
code("""# Scoreboard: screenshot this
import json, glob
bit = json.load(open("/content/bit/bench_Bit_2B_Liquid_r5.json")) if glob.glob("/content/bit/bench_*.json") else {}
riv = {}
for p in glob.glob("/content/rivals/bench_*.json"):
    riv[p.split("bench_")[1][:-5].replace("_", " ")] = json.load(open(p)).get("humaneval", {}).get("acc")
best = {"mmlu": ("Qwen", 59.6), "arc_challenge": ("LFM3", 46.9), "arc_easy": ("LFM3", 75.0),
        "hellaswag": ("Qwen", 62.7), "winogrande": ("Qwen", 63.1), "truthfulqa_mc1": ("LFM3", 32.7),
        "gsm8k": ("LF", 80.2), "gsm8k_think": ("LFM3", 90.5), "ai2d": ("LF", 81.2)}
r3 = {"mmlu": 60.4, "arc_challenge": 55.2, "arc_easy": 80.5, "hellaswag": 75.8, "winogrande": 70.1,
      "truthfulqa_mc1": 30.2, "gsm8k": 80.0, "gsm8k_think": 90.5, "ai2d": 81.2}
if riv and any(v is not None for v in riv.values()):
    n, v = max(((k, v) for k, v in riv.items() if v is not None), key=lambda x: x[1])
    best["humaneval"] = (n.split()[0], round(100 * v, 1))
rows = [("MMLU", "mmlu", "acc"), ("ARC-Challenge", "arc_challenge", "acc_norm"), ("ARC-Easy", "arc_easy", "acc_norm"),
        ("HellaSwag", "hellaswag", "acc_norm"), ("Winogrande", "winogrande", "acc"), ("TruthfulQA", "truthfulqa_mc1", "acc"),
        ("GSM8K off", "gsm8k", "acc"), ("GSM8K think", "gsm8k_think", "acc"), ("AI2D", "ai2d", "acc"),
        ("HumanEval", "humaneval", "acc")]
print(f"{'Test':14}{'R5':>7}{'R3':>7}  {'Best rival':16}")
for label, k, m in rows:
    s = f"{100 * bit[k][m]:.1f}" if k in bit else "-"
    b = best.get(k)
    win = "" if k not in bit or not b else ("WIN" if 100 * bit[k][m] > b[1] else "no")
    print(f"{label:14}{s:>7}{r3.get(k, '-')!s:>7}  {(b[0] + ' ' + str(b[1])) if b else '-':16}{win}")
print("rivals HumanEval:", {k: (round(100 * v, 1) if v is not None else None) for k, v in riv.items()})
"""),
]
nb = {"cells": cells, "metadata": {"accelerator": "GPU", "colab": {"provenance": [], "gpuType": "T4"},
      "kernelspec": {"display_name": "Python 3", "name": "python3"}, "language_info": {"name": "python"}},
      "nbformat": 4, "nbformat_minor": 0}
json.dump(nb, open(sys.argv[1], "w"), indent=1)
print("ok")
