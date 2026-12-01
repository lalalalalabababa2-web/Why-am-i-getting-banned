I'm building a series of small language models called "Bit", and I need your help to make the next one: **Bit 250M, with exactly 250,000,000 parameters**. I only have an Android phone (Samsung Galaxy S24 FE, 8 GB RAM), no computer, so everything has to run in Google Colab (free GPU) or Kaggle from my phone's browser. Please give me a complete, copy-paste notebook and step-by-step phone instructions.

## What already exists

My code is public: https://github.com/lalalalalabababa2-web/why-am-i-getting-banned, branch `ccr-fa9c30c3-tkm7p7`, folder `tiny-qa/`.

- `tiny-qa/bit10m.py`: data builder, trainer, evaluator and GGUF exporter, with presets `--size 10m` and `--size 100m`. Modes: `data`, `wiki`, `train`, `eval`, `chat`, `gguf`, `count`. It currently trains on CPU only (`torch.autocast("cpu", dtype=torch.bfloat16)`, no `.to(device)`), so it needs GPU support added.
- `tiny-qa/bit10m_sources.py`: downloads the sources (WordNet, the MUSE English-Spanish dictionary, a filtered Spanish Wiktionary dictionary, Wikipedia shards).
- `tiny-qa/bit10m_compare.py`: head-to-head against SmolLM2-135M-Instruct and TinyStories-8M.
- `tiny-qa/tiny_qa.py`: the earlier character-level models (100K and 1M).

Models so far. All have exact parameter counts and were all trained on a 4-core CPU with no GPU:

| Model | Design | Held-out score |
|---|---|---|
| Bit 100K | character-level GPT-2 style | 93.4% |
| Bit 1M | character-level | 85.2% |
| Bit 10M v2 | Llama-style, 7 layers × 320, BPE 8,163 tokens | 66.5%; and 67.5% vs SmolLM2-135M's 28.3% on 191 shared questions |
| Bit 100M | Llama-style, 18 layers × 640, BPE 16,821, then continued on Wikipedia | 41.1%, worse than 10M: the CPU only gave it ~25M tokens in total |

## What Bit does

It answers simple questions in English and Spanish:

- what a word means (WordNet glosses for English, Spanish Wiktionary definitions written in Spanish)
- word translation English ↔ Spanish (MUSE and Wiktionary)
- maths typed any way (`20+20`, `20×20`, `20*20`, `20/4`, `20÷4`, `¿Cuánto es 9×8?`)
- spelling, roman numerals, number words, capitals, continents, opposites, plurals, animals and small talk
- "I don't know that word." / "No conozco esa palabra." for made-up words

Training format: each example is `<|q|>question<|a|>answer<|end|>`, and the loss is only on the answer tokens. Many examples are packed into 256-token rows, but each one attends only to itself (a block-diagonal causal mask), and positions restart at 0 for every example.

## Goal: Bit 250M

**Exactly 250,000,000 parameters.** Llama architecture: RMSNorm (eps 1e-5), RoPE base 10000 rotating consecutive pairs the way llama.cpp's "normal" rope does, SwiGLU, no biases, input and output embeddings tied.

- hidden size 800, 10 attention heads of 80 (head dim 80), 29 layers, SwiGLU width 2,144, vocabulary 33,113 tokens
- check: 33,113 × 800 + 29 × (4 × 800² + 3 × 800 × 2,144 + 2 × 800) + 800 = 250,000,000
- (For an exact count the width has to divide 250,000,000 = 2⁷ × 5⁹. That's why it's 800 and not 768 or 1024.)

I want it smart in all fields, not just Bit's tasks:

1. **Pretrain** on lots of general text in English and Spanish: for example a FineWeb-Edu sample, all of Simple English Wikipedia, Spanish Wikipedia, and a Spanish web corpus. Aim for as many billions of tokens as the free GPU time allows, and estimate it for me.
2. **Fine-tune** on Bit's question set (built with the same logic as `bit10m.py`'s `data` and `wiki` modes) plus open instruction and chat data in English and Spanish (for example OpenAssistant oasst1/oasst2 filtered to en/es, databricks-dolly-15k, and a Spanish Alpaca translation), so it can talk about anything.
3. Keep Bit's format and skills so it still works in my app.

## Hard requirements for my phone app

My app ("Offline AI", Android) runs **llama.cpp release b11700** and loads a `.gguf` from a link or a file. The GGUF must have:

- **Architecture `llama`**, with tensors named the way llama.cpp expects: `token_embd`, `blk.N.attn_q/attn_k/attn_v/attn_output`, `blk.N.ffn_gate/ffn_up/ffn_down`, `blk.N.attn_norm`, `blk.N.ffn_norm`, `output_norm`, and no `output.weight` when the embeddings are tied.
- **Tokenizer:** byte-level BPE stored as `tokenizer.ggml.model = "gpt2"` with its merges, and pre-tokenizer `"smollm"` (every digit becomes its own token, then the GPT-2 word regex).
  - Train it with Hugging Face `tokenizers` using `pre_tokenizers.Sequence([Digits(individual_digits=True), ByteLevel(add_prefix_space=False)])` so it matches llama.cpp exactly.
  - Special tokens `<|q|>`=0, `<|a|>`=1, `<|end|>`=2, stored as CONTROL tokens.
  - eos and eot = `<|end|>`, and add_bos = false.
- **A Jinja chat template that passes only the latest user message**, and that tests `m.content is string` before it checks the role. llama.cpp checks whether a template reads the system message; if it doesn't, llama.cpp glues the system prompt onto the first question. The current one:
  ```
  {%- set ns = namespace(q='') -%}{%- for m in messages -%}{%- if m.content is string and m.role == 'user' -%}{%- set ns.q = m.content -%}{%- endif -%}{%- endfor -%}{{- '<|q|>' -}}{{- (ns.q | trim)[:300] | trim -}}{%- if add_generation_prompt -%}{{- '<|a|>' -}}{%- endif -%}
  ```
  For a 250M that can chat, you can design a multi-turn template instead, as long as it follows the same rule.
- **`context_length` 32768.** RoPE has no position table to run past.
- **Weights:** Q8_0 for attention and embeddings, and Q5_0 for the feed-forward matrices. That mix lost no accuracy on the 10M.
  - Every row width must be a multiple of 32 (800 and 2,144 are).
  - A 250M file will be about 190 MB, too big for GitHub (100 MB per file). Upload the GGUF to Hugging Face and give me the `resolve/main/...gguf` download link, which my app can open.
- A model card that says it has exactly 250,000,000 parameters.

## Lessons learned (please follow them)

- **Digits must be separate tokens,** or arithmetic fails. Bit 10M v1 scored 16% on adding; v2 with split digits scored 56% or more.
- **Train on every way people type things:** `20+20`, `20×20`, `20x20=`, `What is 15*3?`, all lowercase, no question mark, Spanish without accents or ¿.
- **Each training example should only attend to itself,** with positions restarting per example, so training matches inference exactly.
- **Include made-up words** answered with "I don't know that word." so it doesn't invent definitions.
- **Keep a held-out test set and check none of it leaked into training.** I once found that 9 of 25 comparison questions had leaked.
- **Too few tokens teaches style, not facts.** My 100M got worse when I continued it on Wikipedia with too few tokens: it learned how Wikipedia sentences sound but not the facts (each fact was seen about twice). General knowledge needs billions of tokens, and each fact needs many exposures.
- **Pick the precision for the GPU:** bf16 autocast worked on CPU. On a T4, use fp16 with a GradScaler (the T4 has no fast bf16); use bf16 on an A100 or L4.

## What I need from you

1. **A complete Colab notebook, cell by cell,** that:
   - checks the GPU and mounts Google Drive
   - clones my repo and installs packages
   - downloads the data and trains the 33,113-token tokenizer
   - builds the model and prints its exact parameter count (it must be 250,000,000)
   - pretrains, saving checkpoints to Drive about every 20 minutes and resuming automatically (Colab disconnects)
   - fine-tunes, then evaluates on held-out questions
   - exports the GGUF (Q8/Q5 mix) and uploads it to Hugging Face
2. **Realistic time estimates** on the free T4, and on Kaggle's free GPUs, and how to split the work across sessions.
3. **Simple step-by-step instructions** I can follow on my phone.
4. **A quick test** I can run in the notebook to check the GGUF with llama.cpp before I download it.
