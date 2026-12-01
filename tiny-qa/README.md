# Bit: a 100,000-parameter AI for simple questions

A tiny transformer (the same design as the big chat models, shrunk way down) trained from
scratch to answer simple questions: arithmetic, bigger/smaller, odd/even, counting, capitals,
colours, animal sounds and babies, legs, opposites, plurals, days and months, simple facts,
yes/no, and a bit of small talk.

It runs in a phone browser with no server: `web/index.html` loads `web/bit.js` (the model in
plain JavaScript) and `web/brain.bin` (the 100,000 weights, 400 KB).

| | |
|---|---|
| Model | character-level transformer: 4 layers, 48 wide, 4 attention heads, 130-character context |
| Parameters | exactly 100,000 (the output layer reuses the letter embeddings) |
| Training data | ~18,600 generated questions across 19 topics, nothing downloaded |
| Test data | ~2,400 questions held back from training |
| Training | PyTorch, AdamW, ~15 minutes on 4 CPU cores |

## Run it in the Offline AI app (GGUF)

`bit-100k.gguf` (6.7 MB) runs in the app like any other model. In the Models screen, paste this
link where it takes a link:

```
https://raw.githubusercontent.com/lalalalalabababa2-web/why-am-i-getting-banned/ccr-fa9c30c3-tkm7p7/tiny-qa/bit-100k.gguf
```

Two settings matter for Bit:

- **Compact conversation memory: off** (the default). That setting stores memory in 8-bit
  blocks of 32 numbers and Bit's rows are 48 wide, so loading fails with a "not enough memory"
  message that is really this.
- **Temperature: 0** gives its best answer every time. At the default 0.7 it matched the
  best answer on 196 of 200 test questions.

Each question is answered on its own: the GGUF's chat template passes Bit only your latest
message, lowercased and tidied the way its training questions were (`7x8` → `7 x 8`, no `?`).
It has no memory of earlier turns, which also keeps every prompt inside the 130 positions it
was trained on. The positions table in the file is padded to 32,768 rows so that no context
size in the app can read past it.

Tested with the app's own `engine.cpp` and its llama.cpp version (b11700) on Linux: it loads as
`gpt2`, answers 200 of 200 held-out questions exactly as the Python model does, survives a
5,000-character message, and stays under position 75 across a 200-turn conversation.
`python3 tiny-qa/tiny_qa.py gguf` rebuilds the file from `bit.pt`.

## Results

On 2,380 questions it never saw in training: **93.4%** right. On its training questions: 100%.

| Topic | Held-out right |
|---|---:|
| Bigger / smaller | 97.9% |
| Odd or even | 97.9% |
| Counting | 98.3% |
| Adding | 96.2% |
| Opposites | 94.6% |
| Colours | 93.3% |
| Capitals | 81.8% |
| Taking away | 80.7% |
| Languages | 77.8% |
| Times tables | 60.8% |
| Plurals | 57.1% |
| Legs and counts | 56.0% |
| Days and months | 46.7% |
| Baby animals | 40.0% |
| Animal sounds | 100% (10 questions) |

The weak ones are where the test asks a fact in a phrasing it never saw and there were only two
or three phrasings to learn from, and times tables, where it has to work out products of pairs
it never saw. Adding and comparing generalise well.

## The 100,000

| Part | Shape | Count |
|---|---|---:|
| Letter embeddings | 48 × 48 | 2,304 |
| Position embeddings | 130 × 48 | 6,240 |
| Each of 4 layers: 2 layer norms, attention (q, k, v, out), MLP 48 → 136 → 48 | | 22,840 × 4 = 91,360 |
| Final layer norm | 2 × 48 | 96 |
| **Total** | | **100,000** |

## How the test is fair

Arithmetic, comparisons, odd/even and counting hold back whole number pairs: if `14 + 7` is in
the test set, no phrasing of `14 + 7` was ever in training, so getting it right means it worked
the sum out. Fact topics hold back one phrasing of a fact it learned in other words, so the test
checks it understands a rephrased question rather than a memorised string.

## Run it

On a computer with Python 3.9+:

```bash
pip3 install torch numpy
python3 tiny-qa/tiny_qa.py count    # list all 100,000 parameters
python3 tiny-qa/tiny_qa.py chat     # ask it things in the terminal
python3 tiny-qa/tiny_qa.py train    # retrain from scratch, re-exports web/brain.bin
```

To use the web page from a checkout, serve the folder (browsers block `fetch` from `file://`):

```bash
python3 -m http.server -d tiny-qa/web 8000   # then open http://localhost:8000
```

## Limits

It only knows what is in its training set. Ask it something outside that and it still answers,
confidently and usually wrong, because it has no way to know what it doesn't know. The
"% sure" stamp on the web page is the lowest probability it gave any letter of its answer;
low numbers are a decent hint it is guessing.
