# Bit: tiny AIs for simple questions

Small transformers (the same design as the big chat models, shrunk way down), trained from
scratch to answer simple questions, each with an exact parameter count: 100K and 1M below, and
**Bit 10M**, which says what words mean in English and Spanish, in its own section further down.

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

## Bit 10M: what words mean, in English and Spanish

Exactly **10,000,000 parameters**. Ask it what a word means in English or Spanish, how to say a
word in the other language, simple maths in either, spelling, and everything Bit 1M knows.

```
https://raw.githubusercontent.com/lalalalalabababa2-web/why-am-i-getting-banned/ccr-fa9c30c3-tkm7p7/tiny-qa/bit-10m.gguf
```

20 MB. Paste the link in the app's Models screen. Temperature 0 gives its best answer; compact
conversation memory works with it.

| | |
|---|---|
| Design | Llama-style: RMSNorm, rotary positions, SwiGLU, tied embeddings. 7 layers, 320 wide, five 64-wide heads, 672-wide SwiGLU |
| Tokenizer | its own byte-level BPE, 8,163 tokens, every digit a token of its own (llama.cpp pre-tokenizer `smollm`) |
| Training data | 174,392 questions in 39 topics: WordNet definitions for 15,000 English words, Spanish Wiktionary definitions (in Spanish) for 15,000 Spanish words, 12,000 translations each way (MUSE and Wiktionary), Spanish maths and numbers, 3,000 made-up words it should not know, spelling, and Bit 1M's topics |
| Training | 2,400 steps of 32 × 256 tokens in bf16 on 4 CPU cores (Intel AMX), 53 minutes; questions are packed together but each attends only to itself |
| Code | `bit10m.py` (data, train, eval, chat, gguf, count), `bit10m_compare.py` |

**Held-out results** (questions it never saw; 830 of 1,249 = 66.5% exactly right overall):

| Topic | Right |
|---|---:|
| English meanings (asked in a new way) | 74% |
| Spanish meanings (asked in a new way) | 94% |
| English → Spanish | 48% |
| Spanish → English | 66% |
| Made-up words → "I don't know" | 98% |
| Spelling English words it never saw | 86% |
| Spelling Spanish words it never saw | 76% |
| Spanish maths | 82% |
| Spanish number words | 56% |
| Adding | 56% |
| Taking away | 50% |
| Times tables | 60% |
| Odd or even | 82% |
| English number words | 62% |
| Roman numerals | 56% |
| Capitals | 86% |
| Opposites | 94% |
| Continents | 76% |
| Past tense of verbs it never saw | 2% |

v1 of this model scored 47.1%: its tokenizer joined digits, so "47" was one token and it could
not work sums out. v2 splits every digit; odd/even went from 40% to 82%, roman numerals from 2%
to 56%.

**Against public models**, on 191 held-out questions with one right answer (translations both
ways, maths in both languages, capitals, opposites) that none of them trained on, scored leniently
(the right word or number anywhere in the first line, ignoring case and accents):

| Model | Parameters | Right |
|---|---:|---:|
| **Bit 10M** | 10,000,000 | **67.5%** |
| SmolLM2-135M-Instruct | 134,515,008 | 28.3% |
| TinyStories-8M | 19,702,528 | 1.0% |

What that does and does not show: the questions are the kinds Bit was trained for, and SmolLM2 is
a general model that knows far more about the world and writes far better. Bit is a specialist
that beats a 13× bigger generalist at its speciality. TinyStories-8M, the best-known model of its
size class, writes children's stories and cannot answer questions at all.

Checked in the app's own `engine.cpp` (llama.cpp b11700): it loads as `llama` and gives the
Python model's exact answer on 100 of 100 held-out questions.

Weak spots: some translations (`dog` comes out wrong), and past tenses of verbs it never saw
(it memorised the ones it trained on instead of learning "add -ed").

## Bit 100M: an honest result

Exactly **100,000,000 parameters**: Llama-style, 18 layers, 640 wide, ten 64-wide heads, a
1,728-wide SwiGLU, its own 16,821-token tokenizer. File: `bit-100m.gguf` (84.5 MB, Q8_0/Q5_0).

```
https://raw.githubusercontent.com/lalalalalabababa2-web/why-am-i-getting-banned/ccr-fa9c30c3-tkm7p7/tiny-qa/bit-100m.gguf
```

It was trained on this 4-core CPU: 4,800 steps on ~280,000 questions (twice Bit 10M's words),
then 4,000 more steps that added Wikipedia (questions from the first sentence of ~44,000 Simple
English and Spanish articles, and 27,000 opening paragraphs to read) and sums typed every way
(`20+20`, `20×20`, `20*20`, `20/4`). About 25 million tokens in all, over nine hours.

**It scores 41.1% on 353 held-out questions, below Bit 10M v2's 66.5%.** Spanish maths 10/10,
made-up words 9/10, adding 8/10, but English meanings 0/10 and Wikipedia 2/10 in English and
0/10 in Spanish. It learned the style of Wikipedia's first sentences without the facts ("Albert
Einstein (born 19 July 1945) is an English singer-songwriter"): each fact was seen about twice.

The lesson: a model this size needs hundreds of millions of tokens at least, and general
knowledge needs billions; a CPU gives it about 3 million an hour. Use Bit 10M v2 for answers.
`bit-100m-preview.gguf` is the same model at step 4,400 of the first run, before Wikipedia.
The next step, Bit 250M on a free GPU, is planned in `CHATGPT_250M_PROMPT.md`.

## Bit 1B: Qwen3.5-0.8B, fine-tuned into Bit

Not trained from scratch: **Qwen3.5-0.8B** (752,393,024 parameters in the language model, by
the Qwen team at Alibaba, Apache 2.0) fine-tuned with LoRA (rank 64, 40.9M trainable, then merged)
on two free Kaggle T4s in 1 h 50 min. Code: `bit1b_kaggle.py`.

Version 2 (December 4, 2026) answers its name, maker and model as **Bit 1B, made by Larpbase**.
Version 1 often answered them as Qwen. Questions about itself, 55 answers in all, sampled: answers
that mention Qwen went from 34 / 55 to 1 / 55 (Q8_0) and 3 / 55 (Q4_K_M). It names its base model
only when asked what it is built on. Same links; download again to get it.

It learned from 58,473 examples (11.6M tokens):

- **15,178 answers written by Qwen3.6-35B-A3B** (`bit_teacher_kaggle.py`), each seen twice:
  general questions, Wikipedia topics, chat, code and word problems, in English and Spanish.
  `teacher_check.py` first dropped the 1,043 Wikipedia answers whose names and numbers were
  mostly not in the article, and the multiplication signs the teacher run had stripped were put back.
- **14,000 web-result examples** in the app's web-search format (SQuAD v2, SQuAD-es v2), with
  `[1]` citations, and "the results don't say" when they don't.
- **6,252 follow-ups** ("And Spain?", "times 2?", "Translate it to Spanish").
- **6,356 of Bit's own questions**, and its name, maker and small talk.

Answers that repeat themselves were removed from the training data, and the chat template makes
every reply start with an empty `<think></think>`, so it never thinks forever, whatever the
app's thinking switch says.

Tested in the app's own engine (`engine.cpp`, llama.cpp b11700) at the app's default sampling:

| | Qwen3.5-0.8B | Bit 1B Q8_0 | Bit 1B Q4_K_M |
|---|---|---|---|
| Repeats itself or never ends (40 open questions, 700-token cap) | 13 / 40 | **0 / 40** | **0 / 40** |
| Median answer length | 567 tokens | 57 tokens | 57 tokens |

On Kaggle (Python, held-out): answers from web results 72 → 79 of 120 right; loss per answer
token on held-out teacher answers 1.72 → 1.43 (chat), 0.64 → 0.23 (maths), 1.15 → 0.15 (web
results). Follow-ups, maths, translation, code and made-up words ("I don't know that word.")
work.

Files are on Hugging Face (too big for GitHub): https://huggingface.co/Jaydonpalmer/Bit-1B-GGUF.
Paste one of these links in the app's Models screen:

```
https://huggingface.co/Jaydonpalmer/Bit-1B-GGUF/resolve/main/bit-1b-Q8_0.gguf
https://huggingface.co/Jaydonpalmer/Bit-1B-GGUF/resolve/main/bit-1b-Q4_K_M.gguf
```

Q8_0 (834 MB) is recommended; Q4_K_M (542 MB) is smaller. App settings: context 2048–4096; repeat
penalty 1.0 is fine (1.1 is optional).

Limits, honestly: it is a 0.8B. Without web search it still makes up facts about obscure people
and recent events (asked about GTA 6, it invented a date), and asked for its parameter count it
often answers wrongly. Turn web search on for facts, or use Bit 2B.

## Bit 2B: Qwen3.5-2B, fine-tuned into Bit

The same recipe on **Qwen3.5-2B** (1,881,825,088 parameters in the language model, by the Qwen
team at Alibaba, Apache 2.0): LoRA rank 64 (62.5M trainable, then merged) on two Kaggle T4s in
1 h 53 min, with the frozen weights in fp16 so it fits. Same code, run with
`BIT_BASE=Qwen/Qwen3.5-2B BIT_NAME="Bit 2B" BIT_BASE_FP16=1 BIT_TEACHER_REPEAT=1` (the teacher's
answers seen once instead of twice: 43,323 examples, 9.7M tokens).

Tested in the app's own engine (llama.cpp b11700) at the app's default sampling:

| | Bit 2B Q8_0 | Bit 2B Q4_K_M |
|---|---|---|
| Repeats itself or never ends (40 open questions, 700-token cap) | **0 / 40** | **0 / 40** |
| Median answer length | 62 tokens | 59 tokens |
| Questions about itself that mention Qwen (55 answers, sampled) | 3 / 55 | 2 / 55 |

On Kaggle (Python, held-out): Qwen3.5-2B repeated itself or never ended on 15 of 20 sampled
questions, Bit 2B on 0 of 40; answers from web results 66 → 85 of 120 right; loss per answer token
1.47 → 1.10 (chat), 0.61 → 0.18 (maths), 1.17 → 0.13 (web results). It knows its size ("About
1.88 billion parameters."), says "I'd rather not guess" about people it doesn't know, and didn't
invent a GTA 6 release date.

```
https://huggingface.co/Jaydonpalmer/Bit-2B-GGUF/resolve/main/bit-2b-Q8_0.gguf
https://huggingface.co/Jaydonpalmer/Bit-2B-GGUF/resolve/main/bit-2b-Q4_K_M.gguf
https://huggingface.co/Jaydonpalmer/Bit-2B-GGUF/resolve/main/bit-2b-F16.gguf
https://huggingface.co/Jaydonpalmer/Bit-2B-GGUF/resolve/main/bit-2b-BF16.gguf
```

Q8_0 (2.08 GB) is recommended; Q4_K_M (1.31 GB) is smaller. F16 and BF16 (3.90 GB each) are
uncompressed: BF16 is bit-for-bit the trained weights, and F16 runs faster on phones (0.04% of the
weights, all within 6e-5 of zero, round slightly). About twice as slow as Bit 1B on a
phone. Without web search it can still make up facts about obscure people, and it doesn't know
recent news.
