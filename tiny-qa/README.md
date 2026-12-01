# Bit: tiny AIs for simple questions

Two tiny transformers (the same design as the big chat models, shrunk way down), trained from
scratch to answer simple questions, each with an exact parameter count.

| | Bit 100K | Bit 1M |
|---|---|---|
| Parameters | exactly 100,000 | exactly 1,000,000 |
| Shape | 4 layers, 48 wide, 4 heads of 12 | 8 layers, 96 wide, 3 heads of 32 |
| Context | 130 characters | 291 characters |
| Output layer | shares the letter table | its own |
| Training questions | ~18,600 across 19 topics | ~39,700 across 28 topics |
| Held back for testing | ~2,400 | ~5,200 |
| Training | ~15 min on 4 CPU cores | ~33 min on 4 CPU cores |
| GGUF | `bit-100k.gguf`, 6.7 MB | `bit-1m.gguf`, 16.5 MB |

Both know arithmetic, bigger/smaller, odd/even, counting, capitals, colours, animal sounds and
babies, legs, opposites, plurals, days and months, simple facts, yes/no and some small talk.
Bit 1M also learned spelling, first/last letters and letter counts, number words both ways,
roman numerals to 100, past tenses, continents, ~70 more capitals, what kind of animal
something is and what it eats, currencies and the order of the planets, with bigger number
ranges for the maths.

Both are character-level: they read a question one character at a time (48 characters:
lowercase letters, digits, space and a little punctuation) and write the answer the same way.

## Run them in the Offline AI app (GGUF)

In the Models screen, paste a link where it takes one:

```
https://raw.githubusercontent.com/lalalalalabababa2-web/why-am-i-getting-banned/ccr-fa9c30c3-tkm7p7/tiny-qa/bit-1m.gguf
https://raw.githubusercontent.com/lalalalalabababa2-web/why-am-i-getting-banned/ccr-fa9c30c3-tkm7p7/tiny-qa/bit-100k.gguf
```

Settings:

- **Temperature: 0** gives the best answer every time.
- **Compact conversation memory** works with Bit 1M. Keep it **off** for Bit 100K: that
  setting stores memory in 8-bit blocks of 32 numbers and Bit 100K's rows are 48 wide, so
  loading fails with a "not enough memory" message that is really this.

Each question is answered on its own: the GGUF's chat template passes Bit only your latest
message, lowercased and tidied the way its training questions were (`7x8` → `7 x 8`, no `?`).
It has no memory of earlier turns, which also keeps every prompt inside the positions it was
trained on. The positions table in each file is padded to 32,768 rows so that no context size in
the app can read past it.

Both were tested with the app's own `engine.cpp` and its llama.cpp version (b11700) on Linux,
built with AddressSanitizer:

| | Bit 100K | Bit 1M |
|---|---|---|
| Loads as | `gpt2` | `gpt2` |
| Same answer as the Python model, 200 held-out questions, temperature 0 | 200 / 200 | 200 / 200 |
| Same answer at the app's default temperature 0.7 | 196 / 200 | 195 / 200 |
| With compact conversation memory | does not load | loads; 200 / 200 at temperature 0 |
| Very long message | 5,000 characters, fine | 3,000 characters, fine |

`python3 tiny-qa/tiny_qa.py gguf --size 1m` (or `--size 100k`) rebuilds a file from its `.pt`.

## Results

Graded only on questions held back from training.

| Topic | Bit 100K | Bit 1M |
|---|---:|---:|
| Adding | 96.2% | 98.3% (to 30 + 30) |
| Taking away | 80.7% | 86.8% (to 30) |
| Times tables | 60.8% | 70.8% |
| Bigger / smaller | 97.9% | 94.7% (to 100) |
| Odd or even | 97.9% | 100% (to 200) |
| Counting | 98.3% | 87.3% (to 200) |
| Capitals | 81.8% | 87.1% (~125 countries) |
| Colours | 93.3% | 76.2% |
| Opposites | 94.6% | 98.2% |
| Plurals | 57.1% | 92.9% |
| Days and months | 46.7% | 78.9% |
| Legs and counts | 56.0% | 50.0% |
| Baby animals | 40.0% | 40.0% |
| Languages | 77.8% | 71.4% |
| Animal sounds | 100% | 100% |
| Spelling (words it never saw) | | 84.0% |
| Roman numerals | | 95.8% |
| Number words | | 65.6% |
| Continents | | 81.0% |
| Animal kinds | | 73.1% |
| Past tense (verbs it never saw) | | 8.9% |
| **All held-out questions** | **93.4%** of 2,380 | **85.2%** of 2,037 graded (up to 300 per topic) |

The two totals are not comparable: most of Bit 100K's test is easy bigger/smaller questions,
while Bit 1M's test is capped at 300 per topic and is mostly spelling unseen words, number
words and bigger sums. Topic by topic, Bit 1M is better on most. Bit 100K gets 100% of its
training questions right.

What the numbers say about what each learned:

- **It works things out** where there is a pattern to find: adding, odd/even, roman numerals
  and spelling words it never saw.
- **It memorises** where it can: Bit 1M knows the past tense of every verb it trained on
  (`jump` → `jumped`, `swim` → `swam`) but did not pick up "add -ed" for new verbs.
- **Rephrasings** are hit and miss on topics with only a few ways of asking (baby animals,
  legs, languages).

## How the test is fair

Arithmetic, comparisons, odd/even, counting, number words, roman numerals, spelling and past
tenses hold back whole groups: if `14 + 7` or the word `giraffe` is in the test set, no question
about it was ever in training. Fact topics hold back one phrasing of a fact the model learned in
other words, so the test checks it understands a rephrased question rather than a memorised
string.

## The 100,000

| Part | Shape | Count |
|---|---|---:|
| Letter embeddings | 48 × 48 | 2,304 |
| Position embeddings | 130 × 48 | 6,240 |
| Each of 4 layers: 2 layer norms, attention (q, k, v, out), MLP 48 → 136 → 48 | | 22,840 × 4 = 91,360 |
| Final layer norm | 2 × 48 | 96 |
| **Total** | | **100,000** |

## The 1,000,000

| Part | Shape | Count |
|---|---|---:|
| Letter embeddings | 48 × 96 | 4,608 |
| Position embeddings | 291 × 96 | 27,936 |
| Each of 8 layers: 2 layer norms, attention (q, k, v, out), MLP 96 → 428 → 96 | | 120,332 × 8 = 962,656 |
| Final layer norm | 2 × 96 | 192 |
| Output layer | 96 × 48 | 4,608 |
| **Total** | | **1,000,000** |

The odd sizes (428, 291) are what makes the count come out at exactly 1,000,000 with 32-wide
attention heads, which is also what lets the app's 8-bit memory setting work with it.

## Run it on a computer

With Python 3.9+:

```bash
pip3 install torch numpy
python3 tiny-qa/tiny_qa.py count --size 1m   # list all 1,000,000 parameters
python3 tiny-qa/tiny_qa.py chat  --size 1m   # ask it things in the terminal
python3 tiny-qa/tiny_qa.py train --size 1m   # retrain from scratch, re-exports web/brain-1m.bin
```

`--size` defaults to `100k`. The web page (`web/index.html`) runs both in the browser with
`web/bit.js`; serve the folder to use it from a checkout, since browsers block `fetch` from
`file://`:

```bash
python3 -m http.server -d tiny-qa/web 8000   # then open http://localhost:8000
```

## Limits

They only know what is in their training sets. Ask something outside that and they still
answer, confidently and usually wrong, because they have no way to know what they don't know.
The "% sure" stamp on the web page is the lowest probability Bit gave any letter of its answer;
low numbers are a decent hint it is guessing.
