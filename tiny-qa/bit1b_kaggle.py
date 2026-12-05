#!/usr/bin/env python3
"""
Bit 1B on a Kaggle GPU: Qwen3.5-0.8B (an open model by the Qwen team at Alibaba, Apache 2.0) fine-tuned into Bit.
Bit 2B and Bit 4B are the same recipe on Qwen3.5-2B / -4B: BIT_BASE=Qwen/Qwen3.5-4B BIT_NAME="Bit 4B" BIT_BASE_FP16=1 (the frozen weights
in fp16 so that it fits on a 16 GB T4) BIT_TEACHER_REPEAT=1.

What the fine-tune teaches it:
  - to answer straight away and stop: no thinking that never ends, no sentences said over and over (answers that
    repeat themselves are dropped from the data, and a loop test checks the result)
  - answers written by a much bigger model, Qwen3.6-35B-A3B (the teacher run, bit_teacher_kaggle.py), in English
    and Spanish, with code and worked maths
  - to answer from web results in the exact format the Offline AI app sends, with [1]-style citations, and to say
    when the results don't cover it
  - follow-ups that only make sense after the message before ("And Spain?", "times 3?", "And in Spanish?")
  - its name and who made it, and Bit's skills ("I don't know that word." for made-up words, sums typed any way)

How: LoRA (rank 64) on every linear layer of the language model, base weights frozen in fp32, fp16 autocast with a
GradScaler on T4s (it falls back to fp32 if fp16 keeps overflowing), every GPU it finds, the loss on answer tokens
only. Then it tests the result against the original model (held-out loss, loop test, answers from web results).

Outputs in BIT_OUT (default /kaggle/working):
  bit-1b-lora.safetensors   the adapter alone (small); `python3 bit1b_kaggle.py merge BASE LORA OUT` merges it
  bit-1b-hf/                the merged model in Hugging Face format: the original files with the changed weights,
                            and a chat template that never starts thinking
  bit-1b-q8_0.gguf          for the app, made with the converter of the llama.cpp the app runs (newer converters
                            write Qwen3.5 in a layout the app's llama.cpp cannot load)
  report.json, and the log on stdout

    BIT_SMOKE=1 BIT_BASE=/path/to/Qwen3.5-0.8B BIT_SRC=... python3 bit1b_kaggle.py   # the whole run on a CPU
"""
import gc
import glob
import json
import math
import os
import pickle
import random
import re
import shutil
import subprocess
import sys
import warnings
import time

import numpy as np

T0 = time.time()
SMOKE = os.environ.get("BIT_SMOKE") == "1"
HOURS = float(os.environ.get("BIT_HOURS", "1" if SMOKE else "7"))
OUT = os.environ.get("BIT_OUT", "/kaggle/working")
TMP = os.environ.setdefault("BIT_TMP", "/tmp/bit1b")          # bit250m_kaggle's downloads land here too
BASE = os.environ.get("BIT_BASE", "Qwen/Qwen3.5-0.8B")          # a Hugging Face repo or a local folder
TEACHER = os.environ.setdefault("BIT_TEACHER", "/kaggle/input/**/teacher.jsonl")
NAME = os.environ.get("BIT_NAME", "Bit 1B")                      # e.g. "Bit 2B" with BIT_BASE=Qwen/Qwen3.5-2B
SLUG = NAME.lower().replace(" ", "-")                            # file names: bit-2b-lora.safetensors, ...
BASE_NAME = os.environ.get("BIT_BASE_NAME", BASE.rstrip("/").split("/")[-1])
# Who made the base (for "what are you built on?"), and the questions naming the base's family ("Are you Qwen?"):
# Qwen by default; e.g. BIT_BASE_BY="an open model made from Liquid AI's LFM3 models" for an LFM3 base.
BASE_BY = os.environ.get("BIT_BASE_BY", "an open model by the Qwen team at Alibaba")
BASE_BY_ES = os.environ.get("BIT_BASE_BY_ES", "un modelo abierto del equipo Qwen de Alibaba")
BASE_QS = json.loads(os.environ.get("BIT_BASE_QS", "null")) or {
    "en": ["Are you Qwen?", "Are you Qwen3.5?", "Are you made by Alibaba?", "Are you Tongyi Qianwen?"],
    "es": ["¿Eres Qwen?", "¿Eres de Alibaba?"], "built_on": "Are you built on Qwen?"}
SIZE_TAG = (re.findall(r"\d+(?:\.\d+)?B\b", NAME) or [NAME.split()[-1]])[0]   # "2B" in "Bit 2B Liquid"
BASE_FP16 = os.environ.get("BIT_BASE_FP16") == "1"              # frozen weights in fp16 on the GPU (for 2B on a T4)
REPO = "https://github.com/lalalalalabababa2-web/why-am-i-getting-banned.git"
BRANCH = "ccr-fa9c30c3-tkm7p7"

EPOCHS = float(os.environ.get("BIT_EPOCHS", "1"))
TEACHER_REPEAT = int(os.environ.get("BIT_TEACHER_REPEAT", "2"))  # the teacher's answers, seen this many times per epoch
LR = float(os.environ.get("BIT_LR", "1.5e-4"))
RANK = int(os.environ.get("BIT_RANK", "8" if SMOKE else "64"))
ALPHA = float(os.environ.get("BIT_ALPHA", str(RANK / 2)))
MICRO_TOKENS = int(os.environ.get("BIT_MICRO_TOKENS", "600" if SMOKE else "12288"))  # padded tokens per micro-batch
STEP_TOKENS = int(os.environ.get("BIT_STEP_TOKENS", "1200" if SMOKE else "65536"))   # per optimizer step, all GPUs
MAX_LEN = int(os.environ.get("BIT_MAX_LEN", "2048"))
EVAL_MIN = float(os.environ.get("BIT_EVAL_MIN", "4" if SMOKE else "40"))   # kept at the end for the tests and saving
MERGE = os.environ.get("BIT_MERGE", "1") == "1"
# third_party/llama.cpp in the app (b12900, the first with LFM3 at hand): its converter
LLAMA_APP = os.environ.get("BIT_LLAMA_CPP", "441d0459869d534e94919e61c2193b4b7e8ef4a4")
SMOKE_STEPS = int(os.environ.get("BIT_SMOKE_STEPS", "3"))
# Bit 3B: the output of bit3b_prep_kaggle.py (the cut model, the training data, and the uncut Qwen3.5-4B's top-16
# next-token predictions at every position). Training then also matches those predictions (distillation, weight
# BIT_KD), over the prompts and web text as well as the answers.
PREP = os.environ.get("BIT_PREP")
KD_W = float(os.environ.get("BIT_KD", "1.0"))
# An adapter a run already trained (a path or a glob, e.g. /kaggle/input/**/bit-3b-lora.safetensors): no training,
# only the tests, the merge and the GGUF.
RESUME = os.environ.get("BIT_RESUME")
# A different cut of the same base, from a later cut-only prep run (a glob of its config.json): it replaces the prep
# run's bit-3b-base, and the data's name and size answers are rewritten for it (BIT_RENAME_FROM: the old name).
CUT = os.environ.get("BIT_CUT")
RENAME_FROM = os.environ.get("BIT_RENAME_FROM")

# LoRA goes on these linear layers of the language model (attention, Gated DeltaNet, MLP); the tiny in_proj_a and
# in_proj_b (16 outputs), the norms, the embeddings and the vision tower stay as they are.


def named(s):
    """Bit 1B's texts, for the model being made (NAME on top of BASE_NAME)."""
    return (s.replace("Bit 1B", NAME).replace("bit 1b", NAME.lower()).replace("Bit-1B", NAME.replace(" ", "-"))
            .replace("bit-1b", SLUG)
            .replace('"1B"', f'"{SIZE_TAG}"').replace("Qwen3.5-0.8B", BASE_NAME))


TARGETS = ("q_proj", "k_proj", "v_proj", "o_proj", "in_proj_qkv", "in_proj_z", "out_proj", "gate_proj", "up_proj",
           "down_proj",
           "in_proj", "w1", "w2", "w3")          # LFM3: the short convolutions' in_proj/out_proj and the MLP


def log(*a):
    print(f"[{(time.time() - T0) / 60:7.1f} min]", *a, flush=True)


def sh(cmd):
    log("$", cmd)
    subprocess.run(cmd, shell=True, check=True)


# ---------------------------------------------------------------------------
# The chat format: the base's template with thinking off (Qwen3.5 or LFM3), written out so 100k examples render
# fast. It is checked against tokenizer.apply_chat_template before training.
# ---------------------------------------------------------------------------

_FAMILY = None


def family():
    """"lfm" for Liquid AI's LFM models (and models built from them), "qwen" otherwise: from the base's config."""
    global _FAMILY
    if _FAMILY is None:
        try:
            mt = json.load(open(os.path.join(BASE_DIR, "config.json"))).get("model_type", "")
        except OSError:
            mt = ""
        _FAMILY = "lfm" if mt.startswith("lfm") else "qwen"
    return _FAMILY


def render(msgs):
    if family() == "lfm":
        # LFM3: BOS first; contents as they are; an earlier assistant turn starts with an empty think block.
        last_user = max(i for i, m in enumerate(msgs) if m["role"] == "user")
        s = "<|startoftext|>"
        for i, m in enumerate(msgs):
            c = m["content"]
            if m["role"] == "assistant" and i < last_user:
                c = "<think></think>" + c
            s += f"<|im_start|>{m['role']}\n{c}<|im_end|>\n"
        return s + "<|im_start|>assistant\n<think></think>"
    s = ""
    for m in msgs:
        s += f"<|im_start|>{m['role']}\n{m['content'].strip()}<|im_end|>\n"
    return s + "<|im_start|>assistant\n<think>\n\n</think>\n\n"


GEN_PROMPT = re.compile(r"\{%-? if add_generation_prompt %\}.*\Z", re.S)
NO_THINK = "{%- if add_generation_prompt %}\n    {{- '<|im_start|>assistant\\n<think>\\n\\n</think>\\n\\n' }}\n{%- endif %}\n"
LFM_THINK = re.compile(r"\{%-? set enable_thinking = enable_thinking \| default\(true\) -?%\}")


def pad_id(tok):
    return tok.pad_token_id if tok.pad_token_id is not None else tok.convert_tokens_to_ids("<|endoftext|>")


def no_think_template(t):
    """The base's chat template, but a reply never starts thinking, whatever enable_thinking says (the app turns
    thinking on for models it does not know, and Qwen3.5-0.8B then thinks until it runs out of room)."""
    if LFM_THINK.search(t):                  # LFM3: thinking is one switch at the top
        new, n = LFM_THINK.subn("{%- set enable_thinking = false -%}", t)
    else:
        new, n = GEN_PROMPT.subn(lambda m: NO_THINK, t)
    if n != 1:
        raise RuntimeError("could not find the generation prompt in the chat template")
    return new


# ---------------------------------------------------------------------------
# Data
# ---------------------------------------------------------------------------

def load_helpers(qa_dir):
    if qa_dir not in sys.path:
        sys.path.insert(0, qa_dir)
    import bit250m_kaggle as P                 # data builders shared with Bit 250M (web results, follow-ups, ...)
    import bit10m as B                         # Bit's own question set
    B.use_size("10m")
    return P, B


SYSTEMS = ["You are a helpful assistant.", "You are Nyx, a helpful assistant.",
           "You are a warm, friendly assistant. Explain things clearly and simply, like a patient friend would.",
           "You are a helpful assistant. Answer in the language the user writes in."]
BRIEF = "Answer briefly and directly. Use a short paragraph or a short list, and no preamble."
CODER = ("You are an expert programmer. Give working code first, then a short explanation. Prefer clear, idiomatic "
         "code and point out edge cases.")
# What the app adds to a message that is only about the assistant itself (ChatController.aboutYouNote).
ABOUT_NOTE = "\n\n(About you, if it helps: you are Nyx, an AI assistant app that runs on this phone. The model writing this reply is {m}.)"
APP_NAMES = [named(n) for n in ["Bit 1B", "bit-1b", "Bit-1B", "bit-1b-q8_0", "bit-1b-Q4_K_M"]]


def maths_answer(a):
    """The teacher's worked maths ("<think>steps</think>N") as an answer that shows its steps."""
    m = re.match(r"<think>(.*?)</think>(.*)", a, re.S)
    if not m:
        return a
    return f"{m.group(1).strip()}\n\nThe answer is {m.group(2).strip()}."


TIMES = re.compile(r"(?<=\S) {2}(?=\S)")   # the teacher run stripped "*", so "20 * 3" arrived as "20  3"


def _value(seg):
    s = seg.strip().rstrip(".").replace("$", "").replace(",", "").replace("×", "*")
    if not re.fullmatch(r"[\d.\s+\-*/()]+", s) or not re.search(r"\d", s):
        return None
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")              # "2(3)" warns before it fails
            return float(eval(s, {"__builtins__": {}}))
    except Exception:
        return None


def maths_checks(a):
    """False when a plain-number equation in the steps doesn't hold (e.g. "6*1" that arrived as "61")."""
    for part in re.split(r"[\n:]|</?think>|, so |, ", a):
        vs = [_value(x) for x in part.split("=")]
        for x, y in zip(vs, vs[1:]):
            if x is not None and y is not None and abs(x - y) > 0.011:
                return False
    return True


def teacher_fix():
    """Wikipedia answers that teacher_check.py found unsupported by their article, and the worst ones' topics."""
    p = os.path.join(os.path.dirname(os.path.abspath(__file__)), "teacher_fix.json")
    if not os.path.exists(p):
        return set(), []
    d = json.load(open(p, encoding="utf-8"))
    return set(d["drop"]), d["unsure"]


def teacher_items(P, rng):
    drop, _ = teacher_fix()
    items, n_drop, n_bad = [], 0, 0
    for q, a, c in P.teacher_data(rng, []):
        kind = c.split()[-1]
        if q in drop:
            n_drop += 1
            continue
        if kind == "maths":
            a = TIMES.sub(" × ", a)
            if not maths_checks(a):
                n_bad += 1
                continue
            a = maths_answer(a)
        items.append((q, a, c))
    log(f"teacher: dropped {n_drop:,} unsupported Wikipedia answers and {n_bad} maths answers that don't add up")
    return items


def unsure_items(rng):
    """Obscure topics the teacher got wrong: answer that Bit doesn't know, instead of guessing."""
    en = ["I don't have reliable information about {t}, so I'd rather not guess. If you turn on web search, I can "
          "look it up.",
          "I'm not sure about {t}, and I'd rather not guess. Try asking with web search on."]
    es = ["No tengo información fiable sobre {t}, así que prefiero no inventar. Si activas la búsqueda web, puedo "
          "buscarlo.",
          "No estoy seguro sobre {t} y prefiero no inventar. Prueba a preguntar con la búsqueda web activada."]
    forms = {"en": ["Tell me about {t}.", "What is {t}?", "Who is {t}?", "What do you know about {t}?",
                    "What should I know about {t}?", "Explain {t} in simple words."],
             "es": ["Háblame de {t}.", "¿Qué es {t}?", "¿Quién es {t}?", "¿Qué sabes de {t}?",
                    "Explícame {t} con palabras sencillas."]}
    items = []
    for q, lang, t in teacher_fix()[1]:
        for qq in (q, rng.choice([f for f in forms[lang] if f.format(t=t) != q]).format(t=t)):
            items.append((qq, rng.choice(en if lang == "en" else es).format(t=t), "unsure " + lang))
    return items


def identity_items(rng, n_params):
    """Bit 1B's name, maker and size, in English and Spanish, alone and with the note the app adds."""
    pb = f"{n_params / 1e9:.2f}"
    en = [
        # Groups 0-4 (name, maker, model, other AIs, Qwen) say only Bit and Larpbase; the base model is named only
        # when someone asks what Bit is built on (group 5).
        (["Who are you?", "What are you?", "What is your name?", "What's your name?", "Introduce yourself.",
          "Tell me about yourself.", "who r u", "whats ur name", "What should I call you?", "Do you have a name?",
          "What are you called?", "Tell me your name.", "Your name?", "wats ur name", "what is ur name",
          "Who am I talking to?", "Who is this?", "What AI are you?", "What AI am I talking to?"],
         ["I'm Bit 1B, a small AI that runs offline on your phone. Larpbase made me.",
          "I'm Bit 1B, a small AI model made by Larpbase. I run right on your phone, no internet needed. Ask me anything!",
          "My name is Bit 1B. I'm Larpbase's own AI model, and I run offline on your phone."]),
        (["Who made you?", "Who created you?", "Who built you?", "Who trained you?", "Who is your creator?",
          "who made u", "Who developed you?", "Who owns you?", "Which company made you?", "Where do you come from?"],
         ["Larpbase made me, with help from Nyx. I'm Bit 1B, Larpbase's own model.",
          "Larpbase and Nyx made me. I'm Bit 1B."]),
        (["What model are you?", "Which AI model are you?", "What LLM are you?", "What model is this?",
          "Which model am I talking to?", "What language model are you?", "what model r u"],
         ["I'm Bit 1B, Larpbase's own model.",
          "I'm Bit 1B, a small model made by Larpbase. I run offline on your phone."]),
        (["Are you ChatGPT?", "Are you GPT-4?", "Are you Gemini?", "Are you Claude?", "Are you made by OpenAI?",
          "Are you Siri?", "Are you Llama?", "Are you DeepSeek?"],
         ["No, I'm Bit 1B, a small model made by Larpbase. I run offline on your phone."]),
        (BASE_QS["en"],
         ["No, I'm Bit 1B, Larpbase's own model. Larpbase built me from an open-source base and trained me into Bit."]),
        (["What are you based on?", "What's your base model?", "What base model do you use?", "Are you a fine-tune?",
          BASE_QS["built_on"]],
         [f"I'm Bit 1B. Larpbase built me from Qwen3.5-0.8B, {BASE_BY}, and trained me into Bit."]),
        (["How many parameters do you have?", "How big are you?", "What size are you?", "How large is your model?",
          "How many parameters does Bit 1B have?"],
         [f"About {pb} billion parameters. \"1B\" is the rounded name; it's small enough to run on a phone."]),
        (["What can you do?", "What can I ask you?", "Help", "What are you good at?", "What do you know?"],
         ["I can answer questions, explain things simply, help with writing, maths and code, and translate between "
          "English and Spanish. When web search is on, I answer from the results and cite them. I'm small, so "
          "double-check anything important."]),
        (["Do you need the internet?", "Do you work offline?", "Are you online?", "Do you need wifi?"],
         ["No, I run completely on your phone. Web search is optional: when it's on, I read what it finds and answer "
          "from it."]),
        (["Do you speak Spanish?", "Can you speak Spanish?", "Do you know Spanish?"],
         ["Yes! Sí, hablo español. I can chat and answer in English or Spanish."]),
    ]
    es = [
        (["¿Quién eres?", "¿Qué eres?", "¿Cómo te llamas?", "¿Cuál es tu nombre?", "Preséntate.", "Háblame de ti.",
          "quien eres", "como te llamas", "¿Tienes nombre?", "¿Con quién hablo?", "¿Qué IA eres?", "cual es tu nombre"],
         ["Soy Bit 1B, una IA pequeña que funciona sin internet en tu teléfono. Me creó Larpbase.",
          "Soy Bit 1B, un modelo de IA pequeño hecho por Larpbase. Funciono en tu teléfono, sin internet. ¡Pregúntame "
          "lo que quieras!",
          "Me llamo Bit 1B. Soy el modelo de IA de Larpbase y funciono sin internet en tu teléfono."]),
        (["¿Quién te hizo?", "¿Quién te creó?", "¿Quién te entrenó?", "¿Quién te programó?", "quien te creo",
          "¿Qué empresa te hizo?"],
         ["Me hicieron Larpbase y Nyx. Soy Bit 1B, el modelo de Larpbase.",
          "Me creó Larpbase, con ayuda de Nyx. Soy Bit 1B."]),
        (["¿Qué modelo eres?", "¿Qué modelo de lenguaje eres?", "¿Con qué modelo hablo?", "que modelo eres"],
         ["Soy Bit 1B, el modelo de Larpbase.",
          "Soy Bit 1B, un modelo pequeño hecho por Larpbase. Funciono sin internet en tu teléfono."]),
        (["¿Eres ChatGPT?", "¿Eres Gemini?", "¿Eres de OpenAI?", "¿Eres Llama?"],
         ["No, soy Bit 1B, un modelo pequeño hecho por Larpbase. Funciono sin internet en tu teléfono."]),
        (BASE_QS["es"],
         ["No, soy Bit 1B, el modelo de Larpbase. Larpbase me creó a partir de una base de código abierto y me entrenó "
          "para ser Bit."]),
        (["¿En qué modelo estás basado?", "¿Cuál es tu modelo base?"],
         [f"Soy Bit 1B. Larpbase me creó a partir de Qwen3.5-0.8B, {BASE_BY_ES}, y me entrenó para ser Bit."]),
        (["¿Cuántos parámetros tienes?", "¿Qué tan grande eres?", "¿De qué tamaño eres?"],
         [f"Unos {pb.replace('.', ',')} mil millones de parámetros. \"1B\" es el nombre redondeado; soy lo bastante "
          "pequeño para funcionar en un teléfono."]),
        (["¿Qué sabes hacer?", "¿Qué puedes hacer?", "Ayuda", "¿Qué te puedo preguntar?"],
         ["Puedo responder preguntas, explicar cosas con sencillez, ayudarte a escribir, con matemáticas y con código, "
          "y traducir entre español e inglés. Si la búsqueda web está activada, respondo con los resultados y los "
          "cito. Soy pequeño, así que comprueba lo importante."]),
        (["¿Necesitas internet?", "¿Funcionas sin internet?", "¿Funcionas sin conexión?"],
         ["No, funciono por completo en tu teléfono. La búsqueda web es opcional: si está activada, leo lo que "
          "encuentra y respondo con eso."]),
        (["¿Hablas inglés?", "¿Sabes inglés?"], ["Sí. Yes, I speak English too: puedo responder en español o en inglés."]),
    ]
    # With the app's note ("you are Nyx ... the model writing this reply is ..."): Nyx is the app, Bit 1B the model.
    noted = {
        "en": ["I'm Nyx, the AI assistant in this app, running right on your phone. The model writing this reply is "
               "Bit 1B, Larpbase's own model.",
               "I'm Nyx, an assistant app that runs on your phone. Under the hood, the model answering you is Bit 1B, "
               "made by Larpbase."],
        "es": ["Soy Nyx, el asistente de esta app, y funciono en tu teléfono. El modelo que escribe esta respuesta es "
               "Bit 1B, el modelo de Larpbase.",
               "Soy Nyx, una app de asistente que funciona en tu teléfono. El modelo que te responde es Bit 1B, hecho "
               "por Larpbase."],
    }
    small = [
        (["Hi", "Hello", "Hey", "Hi there", "Good morning", "yo", "hii"],
         ["Hi! What can I help you with?", "Hey! What's on your mind?", "Hello! Ask me anything."]),
        (["Hola", "Buenos días", "Buenas tardes", "Buenas noches", "Qué tal", "holaa"],
         ["¡Hola! ¿En qué te puedo ayudar?", "¡Hola! ¿Qué tienes en mente?", "¡Buenas! Pregúntame lo que quieras."]),
        (["How are you?", "How's it going?", "how r u"], ["I'm good, thanks! What can I do for you?"]),
        (["¿Cómo estás?", "¿Qué tal estás?", "como estas"], ["¡Bien, gracias! ¿En qué te ayudo?"]),
        (["Thank you", "Thanks", "Thanks a lot", "ty"], ["You're welcome!", "Anytime!"]),
        (["Gracias", "Muchas gracias", "Mil gracias"], ["¡De nada!", "¡Con gusto!"]),
        (["Bye", "Goodbye", "See you"], ["Bye! Come back anytime."]),
        (["Adiós", "Chao", "Hasta luego"], ["¡Adiós! Vuelve cuando quieras."]),
    ]

    def variants(q):
        out = [q, q.lower(), q.rstrip("?.!"), q.lower().rstrip("?.!").lstrip("¿¡")]
        return list(dict.fromkeys(out))
    items = []
    for lang, table in (("en", en), ("es", es)):
        for gi, (qs, ans) in enumerate(table):
            for q in qs:
                for v in variants(q):
                    for _ in range(2):
                        items.append((v, rng.choice(ans), f"identity ({lang})"))
                    if rng.random() < 0.6:
                        note = v + ABOUT_NOTE.format(m=rng.choice(APP_NAMES))
                        items.append((note, rng.choice(noted[lang] if gi < 5 else ans), f"identity, app note ({lang})"))
    for qs, ans in small:
        for q in qs:
            for v in variants(q):
                items.append((v, rng.choice(ans), "small talk"))
    return [(named(q), named(a), c) for q, a, c in items]


def bit_skill_items(B, src, rng):
    """A slice of Bit's own question set: made-up words ("I don't know that word."), meanings, translations,
    spelling, capitals, sums typed any way. Bit's small talk and its old name and size are left out."""
    train, _, _ = B.build(src, seed=0)
    cap = {"unknown words": 1500, "meaning (en)": 400, "meaning (es)": 400, "english to spanish": 300,
           "spanish to english": 300}
    by = {}
    for q, a, c in train:
        by.setdefault(c, []).append((q, a, c))
    out = []
    for c, rows in sorted(by.items()):
        if re.search(r"small talk|chat|about", c):
            continue
        rng.shuffle(rows)
        out += rows[: cap.get(c, 80)]
    sums = [(q, a, "sums typed any way") for q, a, c, g, sp in B.maths_formats(rng) if sp != "test"]
    rng.shuffle(sums)
    return out + sums[:1000], train


def rag_items(P, rng):
    """Answering from web results, in the app's format (SQuAD v2 and SQuAD-es v2 paragraphs as the results, other
    paragraphs as distractors). The answer comes first with its [k] citation, often followed by the sentence that
    says it; a question the results don't answer gets "The results don't say." (a fifth of them, about).
    Returns (train, test); test items carry (gold span or None) as a fourth field."""
    import pyarrow.parquet as pq

    def rows_en(split):
        for d in pq.read_table(P.hf("rajpurkar/squad_v2", f"squad_v2/{split}-00000-of-00001.parquet")).to_pylist():
            a = d["answers"]
            yield d["title"], d["context"], d["question"], (a["text"][0], a["answer_start"][0]) if a["text"] else None

    def rows_es(split):
        for art in pq.read_table(P.hf("CarPeAs/squad-es-v2-1-filtrado", f"data/{split}-00000-of-00001.parquet")).to_pylist():
            for par in art["paragraphs"]:
                for qa in par["qas"]:
                    ans = qa.get("answers") or []
                    yield (art["title"], par["context"], qa["question"],
                           None if qa.get("is_impossible") or not ans else (ans[0]["text"], ans[0]["answer_start"]))

    def sentence(ctx, s, e):
        a = max(ctx.rfind(". ", 0, s) + 2, 0) if ctx.rfind(". ", 0, s) != -1 else 0
        b = ctx.find(". ", e)
        b = len(ctx) if b == -1 else b + 1
        return " ".join(ctx[a:b].split())

    def make(rows, lang, n, cat):
        rows = list(rows)
        rng.shuffle(rows)
        pool = [(t, c) for t, c, _, _ in rows[:5000]]
        out, n_none = [], 0
        for title, ctx, q, ans in rows:
            if len(out) >= n:
                break
            if ans:
                txt, st = ans
                if ctx[st:st + len(txt)] != txt:
                    continue
                gold = P._window(ctx, st, st + len(txt), 600, rng)
                if txt not in gold:
                    continue
            else:
                if n_none >= 0.2 * n:
                    continue
                n_none += 1
                m = rng.randint(0, max(0, len(ctx) - 1))
                gold = P._window(ctx, m, m, 600, rng)
            passages = []
            for _ in range(rng.choice([0, 1, 1, 2])):
                t2, c2 = rng.choice(pool)
                if t2 != title:
                    passages.append((rng.choice(P.WEB_DOMAINS[lang]), P._window(c2, 0, 0, 350, rng)))
            gi = rng.randint(0, len(passages))
            passages.insert(gi, (rng.choice(P.WEB_DOMAINS[lang]), gold))
            if rng.random() < 0.3:                                    # typed the way people type into search
                q = q.lower().rstrip("?¿ ").lstrip("¿")
            if ans:
                span = ans[0].strip().rstrip(".")
                a = span[:1].upper() + span[1:] + f" [{gi + 1}]."
                sent = sentence(ctx, ans[1], ans[1] + len(ans[0]))
                if rng.random() < 0.6 and 30 < len(sent) < 300 and sent.rstrip(".") != span and sent in gold:
                    a += " " + sent.rstrip(".") + f" [{gi + 1}]."
            else:
                a = P.NO_ANSWER[lang]
            out.append((P.web_prompt(passages, q, rng), a, cat, ans[0] if ans else None))
        return out

    n_en, n_es = (60, 60) if SMOKE else (8000, 6000)
    train = make(rows_en("train"), "en", n_en, "web results (en)") + make(rows_es("train"), "es", n_es, "web results (es)")
    k = 4 if SMOKE else 60
    test = make(rows_en("validation"), "en", k, "web results (en)") + make(rows_es("validation"), "es", k, "web results (es)")
    rng.shuffle(train)
    return [t[:3] for t in train], test


def build_examples(tok, P, B, qa_dir, src, rng):
    """Every training example as (prompt token ids, answer token ids + <|im_end|>, category), and the held-out sets."""
    from safetensors import safe_open
    n_params = 0
    for f in glob.glob(os.path.join(BASE_DIR, "*.safetensors")):
        with safe_open(f, "pt") as sf:
            for k in sf.keys():
                if k.startswith("model.language_model."):
                    n_params += math.prod(sf.get_slice(k).get_shape())
    log(f"language model: {n_params:,} parameters")

    teacher = teacher_items(P, rng)
    held_teacher = teacher[:(20 if SMOKE else 400)]
    teacher = teacher[len(held_teacher):]
    skills, bit_train = bit_skill_items(B, src, rng)
    follow = P.followup_data(rng, bit_train, B)
    caps = {"follow-up maths": 1500, "follow-up words": 1500, "follow-up capitals": 1000}
    seen, kept = {}, []
    for f in follow:
        seen[f[2]] = seen.get(f[2], 0) + 1
        if seen[f[2]] <= caps.get(f[2], 10 ** 9):
            kept.append(f)
    follow = kept
    rag, rag_test = rag_items(P, rng)
    ident = identity_items(rng, n_params) + unsure_items(rng)
    log(f"teacher answers: {len(teacher):,} (+{len(held_teacher)} held out); web results: {len(rag):,} "
        f"(+{len(rag_test)} held out); follow-ups: {len(follow):,}; Bit's skills: {len(skills):,}; "
        f"identity and small talk: {len(ident):,}")
    if not teacher:
        log("WARNING: no teacher answers found at", TEACHER)

    hist = [(q, a) for q, a, c in teacher + skills if len(q) < 300 and len(a) < 600]
    hrng = random.Random(3)
    convs, n_loop = [], 0
    for q, a, c, prev in [(q, a, c, None) for q, a, c in teacher * TEACHER_REPEAT + rag + skills + ident] + follow:
        if P.loops(a):                         # an answer that repeats itself teaches repeating
            n_loop += 1
            continue
        msgs = []
        r = hrng.random()
        if c.split()[-1] == "code" and r < 0.25:
            msgs.append({"role": "system", "content": CODER})
        elif r < 0.2:
            msgs.append({"role": "system", "content": hrng.choice(SYSTEMS + ([BRIEF] if len(a) < 300 else []))})
        if prev is None and hist and hrng.random() < (0.1 if c.startswith("web") else 0.25):
            prev = hrng.choice(hist)             # an unrelated exchange before it: answer the latest message
        if prev:
            msgs += [{"role": "user", "content": prev[0].strip()}, {"role": "assistant", "content": prev[1].strip()}]
        msgs.append({"role": "user", "content": q.strip()})       # (Qwen's template strips them anyway)
        convs.append((msgs, a.strip(), c))
    log(f"dropped {n_loop:,} answers that repeat themselves")

    # The written-out template must match Qwen's own.
    for msgs, _, _ in convs[:300]:
        want = tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=False)
        if want != render(msgs):
            raise RuntimeError(f"chat format mismatch:\n{want!r}\n{render(msgs)!r}")
    end = tok.convert_tokens_to_ids("<|im_end|>")
    ex = []
    for i in range(0, len(convs), 2000):
        part = convs[i:i + 2000]
        xs = tok([render(m) for m, _, _ in part], add_special_tokens=False)["input_ids"]
        ys = tok([a for _, a, _ in part], add_special_tokens=False)["input_ids"]
        for (m, a, c), x, y in zip(part, xs, ys):
            if len(y) <= 1024 and len(x) + len(y) + 1 <= MAX_LEN:     # skip rather than cut
                ex.append((np.array(x, np.int32), np.array(y + [end], np.int32), c))
    rng.shuffle(ex)
    by = {}
    for _, y, c in ex:
        k = c.split(" (")[0]
        by[k] = by.get(k, 0) + len(y)
    log(f"examples: {len(ex):,} of {len(convs):,}; {sum(len(x) + len(y) for x, y, _ in ex) / 1e6:.1f}M tokens, "
        f"{sum(len(y) for _, y, _ in ex) / 1e6:.1f}M of them answers")
    log("answer tokens by kind: " + ", ".join(f"{k} {v / 1e6:.2f}M" for k, v in sorted(by.items(), key=lambda kv: -kv[1])))

    def enc(q, a):
        x = tok(render([{"role": "user", "content": q}]), add_special_tokens=False)["input_ids"]
        return np.array(x, np.int32), np.array(tok(a, add_special_tokens=False)["input_ids"] + [end], np.int32)
    held = [enc(q, a) + (c,) for q, a, c in held_teacher] + [enc(q, a) + (c,) for q, a, c, _ in rag_test]
    return ex, held, rag_test


# ---------------------------------------------------------------------------
# Model: Qwen3.5-0.8B, LoRA added with forward hooks so every module keeps its name (the merge writes the changed
# weights straight back into the original checkpoint).
# ---------------------------------------------------------------------------

def load_model(dev):
    import torch
    import transformers
    from transformers import AutoModelForImageTextToText
    transformers.logging.set_verbosity_error()
    half = BASE_FP16 and dev.type == "cuda"
    # With BASE_FP16 the checkpoint is read in fp16 straight away (a 4B in fp32 would not fit in the machine's memory
    # once per GPU), then everything but the big matrices goes back to fp32, the same as reading it in fp32 and
    # halving the linear, embedding and conv layers. Only the language model goes to the GPU; it is all training uses.
    model = AutoModelForImageTextToText.from_pretrained(BASE_DIR, dtype=torch.float16 if half else torch.float32)
    if half:
        big = (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)
        for m in model.modules():
            if isinstance(m, big):
                continue
            for p in m.parameters(recurse=False):
                p.data = p.data.float()
            for n, b in list(m.named_buffers(recurse=False)):
                if b is not None and b.is_floating_point():
                    m._buffers[n] = b.float()
        from safetensors import safe_open
        exact = {}                                   # the tensors the checkpoint keeps in fp32, without the fp16 trip
        for fn in glob.glob(os.path.join(BASE_DIR, "*.safetensors")):
            with safe_open(fn, "pt") as sf:
                exact.update({k: sf.get_tensor(k) for k in sf.keys() if sf.get_slice(k).get_dtype() == "F32"})
        model.load_state_dict(exact, strict=False)
        model.model.language_model.to(dev)
    else:
        model.to(dev)
    for p in model.parameters():
        p.requires_grad_(False)
    lm = model.model.language_model
    return model, lm


def add_lora(model, dev, r, alpha):
    import torch
    import torch.nn as nn
    import torch.nn.functional as F
    names = [n for n, m in model.named_modules() if isinstance(m, nn.Linear) and n.startswith("model.language_model.")
             and n.rsplit(".", 1)[-1] in TARGETS]
    loras = nn.ModuleDict()
    state = {"on": True}
    g = torch.Generator().manual_seed(0)
    for n in names:
        lin = model.get_submodule(n)
        a = nn.Parameter(torch.empty(r, lin.in_features))
        nn.init.kaiming_uniform_(a, a=math.sqrt(5), generator=g)
        mod = nn.Module()
        mod.a = a
        mod.b = nn.Parameter(torch.zeros(lin.out_features, r))
        loras[n.replace(".", "__")] = mod
        scale = alpha / r

        def hook(m, inp, out, mod=mod, scale=scale):
            if not state["on"]:
                return out
            return out + F.linear(F.linear(inp[0], mod.a.to(inp[0].dtype)), mod.b.to(inp[0].dtype)) * scale
        lin.register_forward_hook(hook)
    loras.to(dev)
    return loras, names, state


def lora_state(loras, names):
    return {f"{n}.lora_a": loras[n.replace('.', '__')].a.detach().float().cpu().contiguous() for n in names} | \
           {f"{n}.lora_b": loras[n.replace('.', '__')].b.detach().float().cpu().contiguous() for n in names}


def save_lora(loras, names, path):
    from safetensors.torch import save_file
    save_file(lora_state(loras, names), path + ".tmp", metadata={"rank": str(RANK), "alpha": str(ALPHA),
                                                                  "base": BASE})
    os.replace(path + ".tmp", path)


# ---------------------------------------------------------------------------
# Training, one process per GPU; the LoRA gradients are summed across GPUs before each step
# ---------------------------------------------------------------------------

def rename_data(prep, data_path):
    """The prep run's data, with the name and size answers (built for RENAME_FROM and the prep run's cut) rewritten
    for NAME and the cut in prep/bit-3b-base. Where a prompt changes, or a distilled answer, the example loses its
    teacher predictions (they no longer line up) and keeps its answer loss; kd_index.npy in prep is rewritten."""
    from transformers import AutoTokenizer
    tok = AutoTokenizer.from_pretrained(os.path.join(prep, "bit-3b-base"))
    old_n = json.load(open(os.path.join(prep, "prep.json")))["language_model_parameters"]
    new_n = json.load(open(os.path.join(prep, "bit-3b-base", "prune.json")))["language_model_parameters"]
    o, n = f"{old_n / 1e9:.2f}", f"{new_n / 1e9:.2f}"
    reps = [(RENAME_FROM, NAME), (RENAME_FROM.lower(), NAME.lower()),
            (RENAME_FROM.replace(" ", "-"), NAME.replace(" ", "-")), (RENAME_FROM.lower().replace(" ", "-"), SLUG),
            (f'"{RENAME_FROM.split()[-1]}"', f'"{NAME.split()[-1]}"'), (f"{o} billion", f"{n} billion"),
            (f"{o.replace('.', ',')} mil millones", f"{n.replace('.', ',')} mil millones")]

    def sub(t):
        for a, b in reps:
            t = t.replace(a, b)
        return t

    def enc(t):
        return np.array(tok(t, add_special_tokens=False)["input_ids"], np.int32)
    data = pickle.load(open(data_path, "rb"))
    index = np.load(os.path.join(prep, "kd_index.npy"))
    ex, n_y, n_x = data["train"], 0, 0
    for i, (x, y, c) in enumerate(ex):
        if c.startswith("general"):                  # web text: "3B" there is not Bit
            continue
        xs, ys = tok.decode(x), tok.decode(y)
        nx, ny = sub(xs), sub(ys)
        if nx == xs and ny == ys:
            continue
        if nx != xs or not no_kd_answer(c):
            index[i, 2] = 0
            n_x += 1
        n_y += ny != ys
        ex[i] = (enc(nx) if nx != xs else x, enc(ny) if ny != ys else y, c)
    np.save(os.path.join(prep, "kd_index.npy"), index)
    out = os.path.join(TMP, "data_renamed.pkl")
    pickle.dump(data, open(out, "wb"))
    log(f"renamed {RENAME_FROM} ({o}B) -> {NAME} ({n}B): {n_y:,} answers rewritten, {n_x:,} examples without the "
        f"teacher's predictions now")
    return out


def make_plan(lengths, micro_tokens, world, accum, epochs, seed):
    """Micro-batches of examples of similar length (padded size <= micro_tokens), shuffled; one step is
    world * accum of them. The same on every process."""
    order = sorted(range(len(lengths)), key=lambda i: lengths[i])
    batches, cur, mx = [], [], 0
    for i in order:
        L = lengths[i]
        if cur and (max(mx, L) * (len(cur) + 1) > micro_tokens or len(cur) >= 64):
            batches.append(cur)
            cur, mx = [], 0
        cur.append(i)
        mx = max(mx, L)
    if cur:
        batches.append(cur)
    rng = random.Random(seed)
    seq = []
    for e in range(math.ceil(epochs)):
        b = batches[:]
        rng.shuffle(b)
        seq += b if e < int(epochs) else b[: int(len(b) * (epochs - int(epochs)))]
    per = world * accum
    return [seq[s:s + per] for s in range(0, len(seq) - per + 1, per)]


def collate(ex, ids, dev, pad):
    import torch
    rows = [np.concatenate([ex[i][0], ex[i][1]]).astype(np.int64) for i in ids]
    T = max(len(r) for r in rows) - 1
    x = torch.full((len(rows), T), pad, dtype=torch.long)
    y = torch.full((len(rows), T), -100, dtype=torch.long)
    am = torch.zeros((len(rows), T), dtype=torch.long)
    for j, i in enumerate(ids):
        r = rows[j]
        n = len(r) - 1
        x[j, :n] = torch.from_numpy(r[:-1])
        am[j, :n] = 1
        p = len(ex[i][0])
        y[j, p - 1:n] = torch.from_numpy(r[p:])
    return x.to(dev), y.to(dev), am.to(dev)


def no_kd_answer(c):
    """Kinds whose answers are Bit's own (its name, maker and size; saying it doesn't know): the uncut Qwen model
    would answer them differently, so only the prompts before them are distilled."""
    return c.startswith(("identity", "unsure", "small talk"))


def kd_counts(ex, kd_index):
    """Per example: answer tokens trained on (none for web text) and positions with the teacher's predictions."""
    n_ce = np.array([0 if c.startswith("general") else len(y) for _, y, c in ex], np.int64)
    n_kd = np.zeros(len(ex), np.int64)
    for i, (x, y, c) in enumerate(ex):
        n = int(kd_index[i, 2])
        if n > 0:
            n_kd[i] = len(x) - 1 if no_kd_answer(c) else n
    return n_ce, n_kd


def collate_kd(ex, ids, dev, pad, kd):
    """collate() plus the teacher's top-k ids and probabilities (renormalised) at every position, and a weight per
    position (1 where distilled)."""
    import torch
    index, KI, KP = kd
    x, y, am = collate(ex, ids, dev, pad)
    B, T = x.shape
    K = KI[0].shape[1]
    ki = torch.zeros((B, T, K), dtype=torch.long)
    kp = torch.zeros((B, T, K), dtype=torch.float32)
    kw = torch.zeros((B, T), dtype=torch.float32)
    for j, i in enumerate(ids):
        c = ex[i][2]
        if c.startswith("general"):
            y[j] = -100
        r, off, n = (int(v) for v in index[i])
        if n <= 0:
            continue
        m = len(ex[i][0]) - 1 if no_kd_answer(c) else n
        if m <= 0:
            continue
        ki[j, :m] = torch.from_numpy(np.asarray(KI[r][off:off + m], dtype=np.int64))
        lp = torch.from_numpy(np.asarray(KP[r][off:off + m], dtype=np.float32))
        kp[j, :m] = torch.softmax(lp, -1)
        kw[j, :m] = 1
    return x, y, am, ki.to(dev), kp.to(dev), kw.to(dev)


_KD_FN = None


def kd_fn():
    """Answer cross-entropy and distillation loss (cross-entropy against the teacher's renormalised top-k) for a
    chunk of positions, from the hidden states and the output layer, with the gradient worked out by hand: the
    248k-wide logits exist once per chunk (forward and backward), not the several copies autograd would keep."""
    global _KD_FN
    if _KD_FN is not None:
        return _KD_FN
    import torch

    class KD(torch.autograd.Function):
        @staticmethod
        def forward(ctx, h, W, y, ki, kp, kw):
            with torch.autocast(h.device.type, enabled=False):
                lg = (h.to(W.dtype) @ W.T).float()
                tgt = lg.gather(1, y.clamp(min=0)[:, None])[:, 0]
                top = lg.gather(1, ki)
                m = lg.amax(-1)
                lse = lg.sub_(m[:, None]).exp_().sum(-1).log_().add_(m)      # logsumexp without another full copy
                del lg
                ce_m = (y != -100).float()
                ce = ((lse - tgt) * ce_m).sum()
                kd = (((lse[:, None] - top) * kp).sum(-1) * kw).sum()
            ctx.save_for_backward(h, W, y, ki, kp, kw, lse)
            return torch.stack([ce, kd])

        @staticmethod
        def backward(ctx, g):
            h, W, y, ki, kp, kw, lse = ctx.saved_tensors
            with torch.autocast(h.device.type, enabled=False):
                ce_m = (y != -100).float()
                p = (h.to(W.dtype) @ W.T).float()
                p.sub_(lse[:, None]).exp_()                                   # softmax, in place
                p.mul_((g[0] * ce_m + g[1] * kw * kp.sum(-1)).to(p.dtype)[:, None])
                p.scatter_add_(1, y.clamp(min=0)[:, None], -(g[0] * ce_m).to(p.dtype)[:, None])
                p.scatter_add_(1, ki, -(g[1] * kw[:, None] * kp).to(p.dtype))
                dh = (p.to(W.dtype) @ W).to(h.dtype)
            return dh, None, None, None, None, None
    _KD_FN = KD
    return KD


def kd_loss(lm, W16, x, y, am, ki, kp, kw, chunk=1024):
    """Summed answer cross-entropy and summed distillation loss over a micro-batch."""
    import torch
    h = lm(input_ids=x, attention_mask=am, use_cache=False).last_hidden_state
    sel = (y != -100) | (kw > 0)
    hs, ys, kis, kps, kws = h[sel], y[sel], ki[sel], kp[sel], kw[sel]
    KD = kd_fn()
    total = torch.zeros(2, device=h.device)
    for i in range(0, len(ys), chunk):
        s = slice(i, i + chunk)
        total = total + KD.apply(hs[s], W16, ys[s], kis[s], kps[s], kws[s])
    return total[0], total[1]


def answer_loss(lm, W16, x, y, am, chunk=1024):
    """Summed cross-entropy over the answer tokens only. The 248k-token output layer is applied to the answer
    positions alone, a chunk at a time, and recomputed in the backward pass instead of kept."""
    import torch
    import torch.nn.functional as F
    from torch.utils.checkpoint import checkpoint
    h = lm(input_ids=x, attention_mask=am, use_cache=False).last_hidden_state
    sel = y != -100
    hs, ys = h[sel], y[sel]

    def part(hc, yc):
        return F.cross_entropy((hc.to(W16.dtype) @ W16.T).float(), yc, reduction="sum")
    total = 0.0
    for i in range(0, len(ys), chunk):
        total = total + checkpoint(part, hs[i:i + chunk], ys[i:i + chunk], use_reentrant=False)
    return total, int(sel.sum())


def worker(rank, world, cfg):
    global T0
    T0 = cfg["t0"]                               # log times from the start of the run, not of this process
    import torch
    cuda = torch.cuda.is_available()
    dist = None
    if world > 1:
        import torch.distributed as dist
        os.environ.setdefault("MASTER_ADDR", "127.0.0.1")
        os.environ.setdefault("MASTER_PORT", str(cfg["port"]))
        dist.init_process_group("nccl", rank=rank, world_size=world)
    dev = torch.device(f"cuda:{rank}" if cuda else "cpu")
    if cuda:
        torch.cuda.set_device(dev)
    torch.manual_seed(1234)
    data = pickle.load(open(cfg["data"], "rb"))
    ex = data["train"]
    model, lm = load_model(dev)
    W16 = lm.embed_tokens.weight.detach().to(torch.float16 if cuda else torch.float32)
    kd = None
    if cfg.get("prep"):
        kd_index = np.load(os.path.join(cfg["prep"], "kd_index.npy"))
        world_t = int(kd_index[:, 0].max()) + 1
        kd = (kd_index, [np.load(os.path.join(cfg["prep"], f"kd_idx_{r}.npy"), mmap_mode="r") for r in range(world_t)],
              [np.load(os.path.join(cfg["prep"], f"kd_lp_{r}.npy"), mmap_mode="r") for r in range(world_t)])
        n_ce, n_kd = kd_counts(ex, kd_index)
        keep = np.nonzero(n_ce + n_kd > 0)[0]          # web text the teacher run had no time for teaches nothing
        ex, n_ce, n_kd = [ex[i] for i in keep], n_ce[keep], n_kd[keep]
        kd = (kd_index[keep], kd[1], kd[2])
        if rank == 0:
            log(f"distillation: teacher predictions for {int((kd_index[:, 2] > 0).sum()):,} of {len(kd_index):,} examples, "
                f"{int(n_kd.sum()) / 1e6:.1f}M positions; answers trained on: {int(n_ce.sum()) / 1e6:.1f}M tokens; "
                f"weight {KD_W}")

    def batch_loss(b):
        """(loss to back-propagate before scaling, answer CE sum, distillation sum) for micro-batch b."""
        if kd is None:
            x, y, am = collate(ex, b, dev, pad)
            ce, _ = answer_loss(lm, W16, x, y, am)
            return ce, ce, torch.zeros((), device=dev)
        x, y, am, ki, kp, kw = collate_kd(ex, b, dev, pad, kd)
        ce, kdl = kd_loss(lm, W16, x, y, am, ki, kp, kw)
        return ce, ce, kdl
    loras, names, state = add_lora(model, dev, RANK, ALPHA)
    params = list(loras.parameters())
    if rank == 0:
        log(f"LoRA rank {RANK} on {len(names)} layers: {sum(p.numel() for p in params):,} trainable parameters")

    def finish(amp):
        # The tests need no talk between the GPUs, so the process group goes first: a GPU whose share of the tests
        # takes longer would otherwise time out the other one waiting at a barrier (NCCL's 10 minutes).
        if dist:
            dist.barrier()
            dist.destroy_process_group()
        model.eval()
        model.gradient_checkpointing_disable()
        res = evaluate(rank, world, cfg, data, lm, W16, state, dev, amp)
        json.dump(res, open(os.path.join(TMP, f"eval_{rank}.json"), "w"), ensure_ascii=False)

    if cfg.get("resume"):                    # a trained adapter: straight to the tests (then main merges it)
        from safetensors.torch import load_file
        sd = load_file(cfg["lora"])
        with torch.no_grad():
            for n in names:
                m = loras[n.replace(".", "__")]
                m.a.copy_(sd[f"{n}.lora_a"])
                m.b.copy_(sd[f"{n}.lora_b"])
        if rank == 0:
            log(f"adapter loaded from {cfg['lora']}: no training")
        finish(cuda)
        return
    model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    model.train()
    pad = data["pad"]

    def allreduce_(t, op=None):
        if dist:
            dist.all_reduce(t, op=op or dist.ReduceOp.SUM)
        return t

    # The optimizer's state is made now, so that the micro-batch test below runs with it already taking its memory.
    opt = torch.optim.AdamW(params, lr=LR, betas=(0.9, 0.999), weight_decay=0.0)
    for p in params:
        opt.state[p] = {"step": torch.tensor(0.0), "exp_avg": torch.zeros_like(p), "exp_avg_sq": torch.zeros_like(p)}
    total_mem = torch.cuda.get_device_properties(dev).total_memory if cuda else 0
    if rank == 0 and cuda:
        log(f"GPU memory before the first batch (weights, LoRA, its optimizer state): "
            f"{torch.cuda.memory_allocated(dev) / 1e9:.1f} of {total_mem / 1e9:.1f} GB")

    def try_batch(b):
        # its own function, so that after running out of memory nothing of the failed batch is left referenced
        with torch.autocast("cuda", dtype=torch.float16):
            _, ce, kdl = batch_loss(b)
        (ce + kdl).backward()

    # Find a micro-batch size that fits: try the biggest micro-batch, halve until it fits on every GPU with some room
    # to spare (the memory gets fragmented over hours of training).
    lengths = [len(x) + len(y) for x, y, _ in ex]
    micro = MICRO_TOKENS
    while True:
        accum = max(1, round(STEP_TOKENS / (world * micro)))
        plan = make_plan(lengths, micro, world, accum, EPOCHS, seed=7)
        if not cuda:
            break
        flat = [b for st in plan for b in st]
        big = max(flat, key=lambda b: len(b) * max(lengths[i] for i in b))
        longest = max(flat, key=lambda b: max(lengths[i] for i in b))
        ok, err, peak = torch.ones(1, device=dev), "", 0
        torch.cuda.reset_peak_memory_stats(dev)
        try:
            for b in (big, longest):
                try_batch(b)
                for p in params:
                    p.grad = None
            peak = torch.cuda.max_memory_allocated(dev)
            if peak > 0.92 * total_mem:
                ok.zero_()
                err = f"fits, but needs {peak / 1e9:.1f} GB: too close to the limit"
        except torch.cuda.OutOfMemoryError as e:
            ok.zero_()
            err = " ".join(str(e).split())[:400]
        for p in params:
            p.grad = None
        gc.collect()
        torch.cuda.empty_cache()
        if allreduce_(ok, dist.ReduceOp.MIN if dist else None).item() == 1:
            if rank == 0:
                log(f"micro-batches of up to {micro:,} tokens fit ({peak / 1e9:.1f} GB); {accum} per GPU per step")
            break
        if rank == 0:
            log(f"micro-batches of {micro:,} tokens: {err or 'out of memory on another GPU'}")
        micro //= 2
        if micro < 512:
            raise RuntimeError("does not fit on the GPU")
        if rank == 0:
            log(f"trying micro-batches of {micro:,} tokens")

    def run_mb(b, n_tok, n_kdp):
        """Forward and backward of micro-batch b: (answer CE sum, distillation sum). If it runs out of memory after
        all (fragmentation), the two halves go one after the other; a single example that does not fit is skipped."""
        try:
            with torch.autocast(dev.type, dtype=torch.float16, enabled=use_amp):
                _, ce, kdl = batch_loss(b)
            scaler.scale(ce / n_tok + KD_W * kdl / n_kdp).backward()
            return ce.item(), kdl.item()
        except torch.cuda.OutOfMemoryError:
            pass
        _ = ce = kdl = None
        gc.collect()
        torch.cuda.empty_cache()
        log(f"[GPU {rank}] out of memory on a micro-batch of {len(b)} example(s): "
            + ("splitting it" if len(b) > 1 else "skipping it"))
        if len(b) == 1:
            return 0.0, 0.0
        a, c = run_mb(b[:len(b) // 2], n_tok, n_kdp), run_mb(b[len(b) // 2:], n_tok, n_kdp)
        return a[0] + c[0], a[1] + c[1]

    steps = len(plan) if not SMOKE else min(len(plan), SMOKE_STEPS)
    warm = max(1, min(20, steps // 10))
    use_amp = cuda
    scaler = torch.amp.GradScaler("cuda", init_scale=4096.0, enabled=use_amp)
    deadline = cfg["t0"] + HOURS * 3600 - EVAL_MIN * 60
    skipped_run, run, run_kd, t_start, t_mark, last_save = 0, None, None, time.time(), None, time.time()

    def lr_at(s):
        if s < warm:
            return LR * (s + 1) / warm
        return LR * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * min(1.0, (s - warm) / max(1, steps - warm)))))

    step = 0
    while step < steps:
        for gr in opt.param_groups:
            gr["lr"] = lr_at(step)
        mbs = plan[step]
        if kd is None:
            n_tok = sum(len(ex[i][1]) for b in mbs for i in b)       # answer tokens in the whole step, all GPUs
            n_kdp = 1
        else:
            n_tok = int(sum(n_ce[i] for b in mbs for i in b))
            n_kdp = max(1, int(sum(n_kd[i] for b in mbs for i in b)))
        has_ce = n_tok > 0                  # a step of web text alone has no answers: no answer loss to report
        n_tok = max(1, n_tok)
        tot, tot_kd = 0.0, 0.0
        for b in mbs[rank::world]:
            c, k = run_mb(b, n_tok, n_kdp)
            tot += c
            tot_kd += k
        for p in params:                  # one at a time: no second copy of all the gradients
            if p.grad is None:
                p.grad = torch.zeros_like(p)
            allreduce_(p.grad)
        tl = allreduce_(torch.tensor([tot], device=dev)).item() / n_tok
        tk = allreduce_(torch.tensor([tot_kd], device=dev)).item() / n_kdp
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(params, 1.0)
        before = scaler.get_scale() if use_amp else 1.0
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        if use_amp and scaler.get_scale() < before:
            skipped_run += 1
            if skipped_run >= 15 and not BASE_FP16:   # fp16 keeps overflowing: carry on in fp32
                use_amp = False
                scaler = torch.amp.GradScaler("cuda", enabled=False)
                if rank == 0:
                    log("fp16 overflowed 15 steps in a row: switching to fp32")
        else:
            skipped_run = 0
        if math.isfinite(tl) and has_ce:
            run = tl if run is None else 0.95 * run + 0.05 * tl
        if math.isfinite(tk):
            run_kd = tk if run_kd is None else 0.95 * run_kd + 0.05 * tk
        step += 1
        if step == 3:
            t_mark = time.time()
        if step == 13 or (SMOKE and step == steps):
            # Fit the plan to the time left: fewer steps (the schedule follows) if it would not finish.
            per = (time.time() - (t_mark or t_start)) / max(1, step - (3 if t_mark else 0))
            can = step + int((deadline - time.time()) / per)
            new = torch.tensor([float(min(steps, can))], device=dev)
            steps = int(allreduce_(new, dist.ReduceOp.MIN if dist else None).item())
            if rank == 0:
                log(f"{per:.1f} s/step: {steps:,} of {len(plan):,} steps fit in the time left "
                    f"(~{per * (steps - step) / 60:.0f} min more)")
        if rank == 0 and (step % (1 if SMOKE else 10) == 0 or step == steps):
            el = time.time() - t_start
            log(f"step {step:,}/{steps:,}  loss {float('nan') if run is None else run:.3f}  "
                + (f"distill {float('nan') if run_kd is None else run_kd:.3f}  " if kd is not None else "")
                + f"lr {lr_at(step - 1):.2e}  {el / 60:.0f} min  {'fp16' if use_amp else 'fp32'}")
        if step % 10 == 0 and step < steps:     # out of time (later batches can be slower): stop everywhere
            late = torch.tensor([float(time.time() > deadline)], device=dev)
            if allreduce_(late, dist.ReduceOp.MAX if dist else None).item() > 0:
                if rank == 0:
                    log(f"out of time: stopping at step {step:,}")
                break
        if rank == 0 and time.time() - last_save > 1800:
            save_lora(loras, names, cfg["lora"])
            last_save = time.time()
    if rank == 0:
        save_lora(loras, names, cfg["lora"])
        log("training done")

    # Tests, split across the GPUs: held-out loss (the original model, then Bit 1B), and generation.
    finish(use_amp)


# ---------------------------------------------------------------------------
# Tests
# ---------------------------------------------------------------------------

def generate(lm, W16, tok, msgs, max_new, dev, amp, stops, gen=None, temp=0.7, top_p=0.95, min_p=0.05):
    """Greedy, or sampled the way the app does (temperature 0.7, top-p 0.95, min-p 0.05, no repeat penalty).
    Returns (text, ended)."""
    import torch
    ids = tok(render(msgs), add_special_tokens=False)["input_ids"]
    out_ids = []
    with torch.no_grad(), torch.autocast(dev.type, dtype=torch.float16, enabled=amp):
        o = lm(input_ids=torch.tensor([ids], device=dev), use_cache=True)
        cache = getattr(o, "cache", None) or getattr(o, "past_key_values", None)
        h = o.last_hidden_state[0, -1]
        for _ in range(max_new):
            logits = (h.to(W16.dtype) @ W16.T).float()
            if gen is None:
                i = int(logits.argmax())
            else:
                p = (logits / temp).softmax(-1)
                p[p < min_p * p.max()] = 0
                sp, si = p.sort(descending=True)
                keep = sp.cumsum(0) - sp < top_p
                sp, si = sp[keep], si[keep]
                i = int(si[int(torch.multinomial(sp / sp.sum(), 1, generator=gen))])
            if i in stops:
                return tok.decode(out_ids), True
            out_ids.append(i)
            o = lm(input_ids=torch.tensor([[i]], device=dev), cache=cache, use_cache=True)
            cache = getattr(o, "cache", None) or getattr(o, "past_key_values", None) or cache
            h = o.last_hidden_state[0, -1]
    return tok.decode(out_ids), False


def rag_right(ans, gold):
    if gold is None:
        return bool(re.search(r"don.?t say|do not say|doesn.?t say|don.?t (cover|mention)|no lo dicen|no (lo )?mencionan|"
                              r"no (lo )?cubren|not (in|covered)", ans, re.I))
    norm = lambda s: re.sub(r"\W+", " ", s.lower()).strip()
    return norm(gold) in norm(ans)


def evaluate(rank, world, cfg, data, lm, W16, state, dev, amp):
    import torch
    from transformers import AutoTokenizer
    P, _ = load_helpers(cfg["qa_dir"])
    tok = AutoTokenizer.from_pretrained(BASE_DIR)
    stops = {tok.convert_tokens_to_ids("<|im_end|>"), tok.eos_token_id, pad_id(tok)} - {None}
    res = {"loss": {}, "loops": [], "rag": [], "samples": []}
    stop_at = cfg["t0"] + HOURS * 3600 - 5 * 60

    # Held-out loss per kind, the original model against Bit 1B.
    held = data["held"][rank::world]
    for on in (False, True):
        state["on"] = on
        sums = {}
        for x, y, c in held:
            k = "web results" if c.startswith("web") else c
            xx, yy, am = collate([(x, y, c)], [0], dev, data["pad"])
            with torch.no_grad(), torch.autocast(dev.type, dtype=torch.float16, enabled=amp):
                l, n = answer_loss(lm, W16, xx, yy, am)
            s = sums.setdefault(k, [0.0, 0])
            s[0] += float(l)
            s[1] += n
        res["loss"]["bit" if on else "base"] = sums

    g = torch.Generator(device=dev).manual_seed(rank)
    loop_qs = P.LOOP_QS[: (4 if SMOKE else len(P.LOOP_QS))]
    mx = 24 if SMOKE else 400
    jobs = ([("loop", True, q, None) for q in loop_qs] + [("loop", False, q, None) for q in loop_qs[::2]]
            + [("rag", on, q, gold) for q, _, _, gold in data["rag_test"] for on in (True, False)]
            + [("sample", True, q, None) for q in data["samples"]])
    for i, (kind, on, q, gold) in enumerate(jobs):
        if i % world != rank or time.time() > stop_at:
            continue
        state["on"] = on
        who = "bit" if on else "base"
        msgs = [{"role": "user", "content": q}]
        if isinstance(q, tuple):
            (pq, pa), q = q
            msgs = [{"role": "user", "content": pq}, {"role": "assistant", "content": pa}, {"role": "user", "content": q}]
        if kind == "loop":
            for how, gg in (("greedy", None), ("sampled", g)) if on else (("sampled", g),):
                text, ended = generate(lm, W16, tok, msgs, mx, dev, amp, stops, gen=gg)
                res["loops"].append({"model": who, "how": how, "q": q, "a": text, "ended": ended,
                                     "loops": (not ended) or P.loops(text)})
        elif kind == "rag":
            text, ended = generate(lm, W16, tok, msgs, 24 if SMOKE else 160, dev, amp, stops)
            res["rag"].append({"model": who, "q": q[-200:], "gold": gold, "a": text, "right": rag_right(text, gold)})
        else:
            text, ended = generate(lm, W16, tok, msgs, 24 if SMOKE else 350, dev, amp, stops)
            res["samples"].append({"q": q, "a": text, "ended": ended})
    state["on"] = True
    return res


# Sample questions; a pair is (earlier exchange, follow-up).
SAMPLES = ["What is love?", "What is the capital of Japan?",
           (("What is the capital of Japan?", "The capital of Japan is Tokyo."), "And of Spain?"),
           (("What does dog mean?", "A dog is a domesticated animal kept as a pet or for work."), "And in Spanish?"),
           (("20+20", "40"), "times 3?"), "Who was Albert Einstein?",
           "Explain photosynthesis simply.", "¿Qué es la fotosíntesis?", "Háblame de Madrid.", "Write a haiku about the sea.",
           "Give me three tips to sleep better.", "What does blorptax mean?", "Who made you?", "¿Quién eres?",
           "How many parameters do you have?", "Write a Python function that reverses a string.",
           "Write a C++ program that prints the numbers 1 to 10.", "20+20", "¿Cuánto es 9×8?",
           "Tom has 3 apples and buys 5 more. Then he eats 2. How many apples does he have?",
           "A shop sells pens for 4 dollars each. How much do 7 pens cost?", "How do you say house in Spanish?",
           "Translate to English: Me gusta mucho la música.", "When gta 6 release"]


def summarize(parts):
    res = {"loss": {}, "loops": [], "rag": [], "samples": []}
    for p in parts:
        for who, sums in p["loss"].items():
            d = res["loss"].setdefault(who, {})
            for k, (l, n) in sums.items():
                s = d.setdefault(k, [0.0, 0])
                s[0] += l
                s[1] += n
        for k in ("loops", "rag", "samples"):
            res[k] += p[k]
    rep = {"held_out_loss": {who: {k: round(l / max(1, n), 4) for k, (l, n) in d.items()} for who, d in res["loss"].items()}}
    log(named("held-out loss per answer token (the original Qwen3.5-0.8B -> Bit 1B):"))
    for k in sorted(rep["held_out_loss"].get("bit", {})):
        log(f"  {k:<28}{rep['held_out_loss'].get('base', {}).get(k, float('nan')):.3f} -> {rep['held_out_loss']['bit'][k]:.3f}")
    lp = {}
    for r in res["loops"]:
        s = lp.setdefault(f"{r['model']} {r['how']}", [0, 0, []])
        s[0] += r["loops"]
        s[1] += 1
        if r["loops"]:
            s[2].append(r["q"])
    rep["loop_test"] = {k: {"looped": v[0], "of": v[1], "which": v[2]} for k, v in lp.items()}
    for k, v in sorted(lp.items()):
        log(f"loop test, {k}: {v[0]}/{v[1]} repeat themselves or never end {v[2][:6]}")
    rg = {}
    for r in res["rag"]:
        s = rg.setdefault(r["model"], [0, 0])
        s[0] += r["right"]
        s[1] += 1
    rep["web_results"] = {k: {"right": v[0], "of": v[1]} for k, v in rg.items()}
    for k, v in sorted(rg.items()):
        log(f"answers from web results, {k}: {v[0]}/{v[1]} right")
    rep["samples"] = res["samples"]
    rep["loop_answers"] = [r for r in res["loops"] if r["model"] == "bit"][:20]
    rep["rag_answers"] = res["rag"][:20]
    for s in res["samples"]:
        log(f"  Q: {s['q']}\n             A: {s['a']}")
    return rep


# ---------------------------------------------------------------------------
# Merge: the adapter written into a copy of the original checkpoint
# ---------------------------------------------------------------------------

def merge(base_dir, lora_file, out_dir):
    import torch
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file
    lo = load_file(lora_file)
    with safe_open(lora_file, "pt") as f:
        meta = f.metadata()
    scale = float(meta["alpha"]) / float(meta["rank"])
    want = {k[: -len(".lora_a")] for k in lo if k.endswith(".lora_a")}
    done = set()
    os.makedirs(out_dir, exist_ok=True)
    for f in sorted(os.listdir(base_dir)):
        src = os.path.join(base_dir, f)
        if f.startswith(".") or f == "README.md" or f.endswith(".gguf") or not os.path.isfile(src):
            continue                             # a repo's own GGUFs would fill Kaggle's 20 GB output disk
        dst = os.path.join(out_dir, f)
        if f.endswith(".safetensors"):
            with safe_open(src, "pt") as sf:
                fmeta = sf.metadata()
            sd = load_file(src)
            for k in list(sd):
                n = k[: -len(".weight")]
                if k.endswith(".weight") and n in want:
                    w = sd[k].float() + scale * (lo[n + ".lora_b"].float() @ lo[n + ".lora_a"].float())
                    sd[k] = w.to(sd[k].dtype).contiguous()
                    done.add(n)
            save_file(sd, dst, metadata=fmeta)
        elif f == "chat_template.jinja":
            open(dst, "w", encoding="utf-8").write(no_think_template(open(src, encoding="utf-8").read()))
        elif f == "tokenizer_config.json":
            d = json.load(open(src, encoding="utf-8"))
            if isinstance(d.get("chat_template"), str):
                d["chat_template"] = no_think_template(d["chat_template"])
            json.dump(d, open(dst, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
        else:
            shutil.copy(src, dst)
    if done != want:
        raise RuntimeError(f"{len(want - done)} LoRA layers not found in the checkpoint: {sorted(want - done)[:3]}")
    card = LFM_CARD.format(name=NAME, base=BASE, base_name=BASE_NAME, base_by=BASE_BY, rank=meta["rank"]) \
        if family() == "lfm" else named(MODEL_CARD).format(rank=meta["rank"])
    open(os.path.join(out_dir, "README.md"), "w", encoding="utf-8").write(card)
    log(f"merged {len(done)} layers into {out_dir}")


MODEL_CARD = """---
license: apache-2.0
base_model: Qwen/Qwen3.5-0.8B
language: [en, es]
---
# Bit 1B

Bit 1B is [Qwen3.5-0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B) (by the Qwen team at Alibaba, Apache 2.0),
fine-tuned by Larpbase with Nyx for the Offline AI app: it answers straight away (it never starts thinking), stops
when it is done, answers from web results with [1]-style citations, follows up on the message before, and knows its
name. Trained with LoRA (rank {rank}) on answers written by Qwen3.6-35B-A3B, SQuAD v2 / SQuAD-es v2 web-result
examples, OpenAssistant oasst2 follow-ups and Bit's own question set, then merged.

The chat template is Qwen's, except that a reply always starts with an empty `<think></think>` block.
"""

LFM_CARD = """---
license: other
license_name: lfm1.0
license_link: LICENSE
base_model: {base}
language: [en, es]
pipeline_tag: image-text-to-text
---
# {name}

{name} is [{base_name}](https://huggingface.co/{base}) ({base_by}), fine-tuned by Larpbase with Nyx for the
Offline AI app: it answers straight away (it never starts thinking), stops when it is done, answers from web results
with [1]-style citations, follows up on the message before, and knows its name. Trained with LoRA (rank {rank}) on
the language model only, on answers written by Qwen3.6-35B-A3B, SQuAD v2 / SQuAD-es v2 web-result examples,
OpenAssistant oasst2 follow-ups and Bit's own question set, then merged. The vision tower and projector are
unchanged, so it still reads images.

Changed files: model.safetensors (the language model's weights), chat_template.jinja (thinking is always off) and
this README. Released under the LFM Open License v1.0 (LICENSE), like its base: LFM3 is by Liquid AI; this is an
independent project, not affiliated with or endorsed by Liquid AI.
"""


# ---------------------------------------------------------------------------

def main():
    global BASE_DIR
    # fewer out-of-memory failures from fragmentation over a long run (the GPU processes inherit this)
    os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    qa_dir = os.environ.get("BIT_QA_DIR")
    if not qa_dir:
        repo = os.path.join(TMP, "repo")
        if not os.path.isdir(repo):
            sh(f"git clone -q --depth 1 -b {BRANCH} {REPO} {repo}")
        qa_dir = os.path.join(repo, "tiny-qa")
        sh(f"{sys.executable} -m pip install -q transformers==5.26.0 safetensors wordfreq nltk tokenizers pyarrow "
           f"huggingface_hub requests")
    import torch
    prep = None
    if PREP:
        hits = glob.glob(os.path.join(PREP, "**", "kd_index.npy"), recursive=True)
        if not hits:
            raise RuntimeError(f"no kd_index.npy under {PREP}")
        prep = os.path.dirname(hits[0])
        local = os.path.join(TMP, "prep")
        if os.path.realpath(prep) != os.path.realpath(local) and not os.path.isfile(os.path.join(local, "kd_index.npy")):
            # Kaggle's input folder reads slowly (and both GPU processes would read it at once): one copy to local disk
            t = time.time()
            cut_src = os.path.join(prep, "bit-3b-base")
            if CUT:
                hits = sorted(glob.glob(CUT, recursive=True))
                if not hits:
                    raise RuntimeError(f"no cut model at {CUT}")
                cut_src = os.path.dirname(hits[0])
                log(f"cut model from {cut_src}: {json.load(open(os.path.join(cut_src, 'prune.json')))}")
            shutil.copytree(cut_src, os.path.join(local, "bit-3b-base"), dirs_exist_ok=True)
            for f in sorted(glob.glob(os.path.join(prep, "kd_*.npy"))) + [os.path.join(prep, f) for f in
                                                                          ("data.pkl", "prep.json")]:
                shutil.copy(f, local + ".part")
                os.replace(local + ".part", os.path.join(local, os.path.basename(f)))
            log(f"copied {prep} to {local} in {(time.time() - t) / 60:.1f} min")
        prep = local
        BASE_DIR = os.path.join(prep, "bit-3b-base")
    elif os.path.isdir(BASE):
        BASE_DIR = BASE
    else:
        from huggingface_hub import snapshot_download
        BASE_DIR = snapshot_download(BASE, local_dir=os.path.join(TMP, "base"), ignore_patterns=["*.gguf"])
    os.environ["BIT_BASE_DIR"] = BASE_DIR
    log(f"base model: {BASE_DIR}; {torch.cuda.device_count()} GPU(s); budget {HOURS} h")
    if prep:
        data_path = os.path.join(prep, "data.pkl")          # built by the prep run, in the order its teacher saw it
        log(f"cut model and data from {prep}")
        if RENAME_FROM:
            data_path = rename_data(prep, data_path)
    else:
        P, B = load_helpers(qa_dir)
        src = os.environ.get("BIT_SRC") or os.path.join(TMP, "src")
        if not os.environ.get("BIT_SRC"):
            sh(f"{sys.executable} {qa_dir}/bit10m_sources.py --src {src}")
        from transformers import AutoTokenizer
        tok = AutoTokenizer.from_pretrained(BASE_DIR)
        ex, held, rag_test = build_examples(tok, P, B, qa_dir, src, random.Random(0))
        data_path = os.path.join(TMP, "data.pkl")
        pickle.dump({"train": ex, "held": held, "rag_test": rag_test, "samples": SAMPLES,
                     "pad": pad_id(tok)}, open(data_path, "wb"))

    lora = os.path.join(OUT, f"{SLUG}-lora.safetensors")
    if RESUME:
        hits = sorted(glob.glob(RESUME, recursive=True))
        if not hits:
            raise RuntimeError(f"no adapter at {RESUME}")
        if os.path.realpath(hits[0]) != os.path.realpath(lora):
            shutil.copy(hits[0], lora)
        log(f"resuming from the trained adapter {hits[0]}")
    cfg = {"data": data_path, "lora": lora, "qa_dir": qa_dir, "t0": T0, "port": 29500 + random.randint(0, 999),
           "prep": prep, "resume": bool(RESUME)}
    world = max(1, torch.cuda.device_count())
    if world > 1:
        import torch.multiprocessing as mp
        mp.spawn(worker, args=(world, cfg), nprocs=world, join=True)
    else:
        worker(0, 1, cfg)
    rep = summarize([json.load(open(os.path.join(TMP, f"eval_{r}.json"))) for r in range(world)])
    json.dump(rep, open(os.path.join(OUT, "report.json"), "w"), ensure_ascii=False, indent=1)
    if MERGE:
        hf_out = os.path.join(OUT, f"{SLUG}-hf")
        merge(BASE_DIR, lora, hf_out)
        try:
            make_gguf(hf_out, os.path.join(OUT, f"{SLUG}-q8_0.gguf"), os.path.join(OUT, f"mmproj-{SLUG}-f16.gguf"))
        except Exception as e:                   # the merged model is there either way
            log("GGUF export failed:", e)
    log("done")


def gguf_input(hf_dir):
    """The merged model without the base repo's own code (its .py files and auto_map entries), so that converting
    it only runs transformers' and llama.cpp's code."""
    def strip(d):
        if isinstance(d, dict):
            return {k: strip(v) for k, v in d.items() if k != "auto_map"}
        return [strip(v) for v in d] if isinstance(d, list) else d

    out = os.path.join(TMP, "gguf-in")
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out)
    for f in os.listdir(hf_dir):
        src, dst = os.path.join(hf_dir, f), os.path.join(out, f)
        if not os.path.isfile(src) or f.endswith(".py"):
            continue
        if f.endswith(".json"):
            json.dump(strip(json.load(open(src, encoding="utf-8"))), open(dst, "w", encoding="utf-8"),
                      ensure_ascii=False, indent=1)
        else:
            try:
                os.link(src, dst)
            except OSError:
                shutil.copy(src, dst)
    return out


def make_gguf(hf_dir, out, mmproj_out):
    """The Q8_0 GGUF, and for a model that sees pictures the vision part (mmproj) in F16, which the app loads
    alongside it."""
    src = os.path.join(TMP, "llama.cpp")
    if not os.path.isdir(src):
        sh(f"git clone -q --filter=blob:none https://github.com/ggml-org/llama.cpp {src} && "
           f"cd {src} && git checkout -q {LLAMA_APP}")
    inp = gguf_input(hf_dir)
    quiet = "2>&1 | grep -vE 'INFO:hf-to-gguf:(blk|token_embd|output|v[.]|mm[.])|Writing:' | tail -20"
    sh(f"cd {src} && {sys.executable} convert_hf_to_gguf.py {inp} --outtype q8_0 --model-name '{NAME}' "
       f"--outfile {out} {quiet}")
    log(f"{out}: {os.path.getsize(out) / 1e6:.0f} MB")
    if "vision_config" in json.load(open(os.path.join(inp, "config.json"))):
        sh(f"cd {src} && {sys.executable} convert_hf_to_gguf.py {inp} --mmproj --outtype f16 --model-name '{NAME}' "
           f"--outfile {mmproj_out} {quiet}")
        log(f"{mmproj_out}: {os.path.getsize(mmproj_out) / 1e6:.0f} MB")
    shutil.rmtree(inp, ignore_errors=True)


BASE_DIR = os.environ.get("BIT_BASE_DIR", BASE)

if __name__ == "__main__":
    if len(sys.argv) == 5 and sys.argv[1] == "merge":
        merge(sys.argv[2], sys.argv[3], sys.argv[4])
    else:
        main()
