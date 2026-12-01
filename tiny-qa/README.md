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
