#!/usr/bin/env bash
# A Bit model (a Hugging Face folder, Qwen3.5 family) to MNN, for the app's MNN engine.
#
# MNN 3.6.2's llmexport with the settings of MNN's own Qwen3.5 downloads (taobao-mnn/Qwen3.5-4B-MNN):
# 4-bit weights in blocks of 64 with zero points, HQQ, the picture encoder included. It also writes
# the older tokenizer.txt (byte for byte what MNN's own Qwen3.5 files carry) and points config.json
# at it, so MNN runtimes from before the binary .mtok tokenizer load the model too; .mtok stays.
# Then a check through pymnn: its name, a sum, and a picture.
#
#   tiny-qa/bit_mnn_export.sh HF_DIR OUT_DIR
#
# Needs: python with torch, transformers, and `pip install MNN==3.6.2 onnx onnxslim yaspin pillow`
# (PYTHON, default python3); MNN's source at MNN_SRC (cloned at 3.6.2 when missing).
set -euo pipefail
HF_DIR="$(cd "$1" && pwd)"
OUT="$2"
PY="${PYTHON:-python3}"
MNN_SRC="${MNN_SRC:-$(dirname "$OUT")/mnn-src}"
if [ ! -d "$MNN_SRC/transformers/llm/export" ]; then
  git clone -q --depth 1 --branch 3.6.2 https://github.com/alibaba/MNN "$MNN_SRC"
fi
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
EXPORT="$MNN_SRC/transformers/llm/export"

# llmexport imports its own utils package, so it runs from its folder
(cd "$EXPORT" && "$PY" llmexport.py --path "$HF_DIR" --export mnn --quant_bit 4 --quant_block 64 --hqq \
   --dst_path "$OUT")

"$PY" - "$EXPORT" "$HF_DIR" "$OUT" <<'PY'
import json, os, sys
export, hf, out = sys.argv[1:]
sys.path.insert(0, export)
from utils.tokenizer import LlmTokenizer
tok = LlmTokenizer.from_pretrained(hf, "qwen3_5")
tok.export_mtok = lambda *a, **k: None          # the text format: what runtimes before .mtok read
tok.export(out)
p = os.path.join(out, "config.json")
c = json.load(open(p))
c.update({"tokenizer_file": "tokenizer.txt", "max_new_tokens": 8192,
          # Qwen3.5's own suggestions, as in MNN's Qwen3.5 downloads; the app may set its own
          "sampler_type": "mixed", "mixed_samplers": ["penalty", "topK", "topP", "min_p", "temperature"],
          "penalty": 1.1, "temperature": 1.0, "topP": 0.95, "topK": 20, "min_p": 0,
          "jinja": {"context": {"enable_thinking": True}}})
for k in ("top_k", "top_p", "repetition_penalty", "tfs_z", "typical", "n_gram", "ngram_factor", "penalty_window"):
    c.pop(k, None)
json.dump(c, open(p, "w"), indent=4)
print("config.json:", json.dumps(c))
PY

# the check: greedy, thinking off
"$PY" - "$OUT" <<'PY'
import json, os, sys, tempfile, time
import MNN.llm as llm
from PIL import Image, ImageDraw
out = sys.argv[1]
img = os.path.join(tempfile.mkdtemp(), "check.jpg")
im = Image.new("RGB", (448, 448), "white")
d = ImageDraw.Draw(im)
d.ellipse((40, 60, 220, 240), fill="red")
d.rectangle((260, 260, 420, 420), fill="blue")
im.save(img)
m = llm.create(os.path.join(out, "config.json"))
m.set_config(json.dumps({"sampler_type": "greedy", "max_new_tokens": 80, "jinja": {"context": {"enable_thinking": False}}}))
m.load()
for q in ["What's your name?", "Who made you?", "What is 17 + 25? Reply with just the number.",
          f"<img>{img}</img>What shapes and colors are in this picture?"]:
    t = time.time()
    a = str(m.response(q, False)).strip()
    print(f"CHECK {q.split('</img>')[-1]!r} -> {a[:240]!r} ({time.time() - t:.1f} s)")
    m.reset()
PY
ls -la "$OUT"
echo "MNN EXPORT DONE: $OUT"
