#!/usr/bin/env python3
"""
Bit 10M and Bit 100M: exactly 10,000,000 or 100,000,000 parameters. Say what words mean in English and Spanish,
translates words between the two, does simple maths in both, and keeps the smaller Bits'
skills (spelling, roman numerals, capitals, opposites and the rest).

A Llama-style transformer (RMSNorm, rotary positions, SwiGLU, tied embeddings), 7 layers,
320 wide, five 64-wide heads, with its own 8,163-token byte-level BPE tokenizer.

Python 3.9+, PyTorch, tokenizers, wordfreq, nltk (for reading WordNet).

    python3 bit10m.py data  --src DIR   build the question set and tokenizer (sources below)
    python3 bit10m.py train             train in bf16 on the CPU, checkpointing as it goes
    python3 bit10m.py eval              grade it on the held-out questions
    python3 bit10m.py chat              ask it things in the terminal
    python3 bit10m.py gguf              write bit-10m.gguf (llama architecture)
    python3 bit10m.py count             list all 10,000,000 parameters

Every mode takes --size 10m (default) or --size 100m (18 layers, 640 wide, ten 64-wide heads, a
16,821-token tokenizer, twice the words).

Sources in --src (downloaded once, not in the repo):
    es_dict.json      first definition and English translations of the 40,000 most common Spanish
                      words, filtered from kaikki.org's Spanish Wiktionary extract (CC BY-SA)
    muse_en_es.txt    MUSE English-Spanish dictionary (dl.fbaipublicfiles.com/arrival/dictionaries)
    nltk/corpora/wordnet   Princeton WordNet 3.0 (nltk_data)
"""

import argparse
import difflib
import json
import math
import os
import random
import re
import sys
import time
import unicodedata

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

HERE = os.path.dirname(os.path.abspath(__file__))
SEQ = 256               # tokens per packed training row

# Two sizes. use_size() copies one into the module globals that the code below reads.
SIZES = {
    "10m": dict(params=10_000_000, V=8163, D=320, L=7, FF=672, NH=5,
                n_en=15000, n_es=15000, n_tr=12000, n_spell_en=3000, n_spell_es=1500,
                steps=2400, batch=32, lr=1.5e-3, warm=150,
                name="Bit 10M", says="10,000,000", gguf="bit-10m.gguf", tokdir="bit10m"),
    "100m": dict(params=100_000_000, V=16821, D=640, L=18, FF=1728, NH=10,
                 n_en=30000, n_es=22000, n_tr=20000, n_spell_en=6000, n_spell_es=3000,
                 steps=6000, batch=16, lr=4e-4, warm=200,
                 name="Bit 100M", says="100,000,000", gguf="bit-100m.gguf", tokdir="bit100m"),
    # Trained on a GPU by bit250m_kaggle.py (pretraining on web text, then Bit's questions and chat data).
    "250m": dict(params=250_000_000, V=33113, D=800, L=29, FF=2144, NH=10,
                 n_en=30000, n_es=22000, n_tr=20000, n_spell_en=6000, n_spell_es=3000,
                 steps=0, batch=0, lr=0.0, warm=0,
                 name="Bit 250M", says="250,000,000", gguf="bit-250m.gguf", tokdir="bit250m"),
}


def use_size(name):
    global SIZE, V, D, L, FF, NH, HD, PARAMS, OUT
    SIZE = dict(SIZES[name], size=name)
    V, D, L, FF, NH = SIZE["V"], SIZE["D"], SIZE["L"], SIZE["FF"], SIZE["NH"]
    HD, PARAMS = D // NH, SIZE["params"]
    OUT = os.path.join(HERE, SIZE["tokdir"])


use_size("10m")
SPECIALS = ["<|q|>", "<|a|>", "<|end|>"]
Q_ID, A_ID, END_ID = 0, 1, 2
ROPE_BASE = 10000.0
NORM_EPS = 1e-5


# ---------------------------------------------------------------------------
# The question set
# ---------------------------------------------------------------------------

def strip_accents(s):
    s = unicodedata.normalize("NFD", s)
    return "".join(c for c in s if unicodedata.category(c) != "Mn").replace("¿", "").replace("¡", "")


def typed(q, rng, spanish=False):
    """Questions the way people type them on a phone: some lowercase, some without '?',
    Spanish sometimes without accents or the opening ¿."""
    r = rng.random()
    if r < 0.35:
        q = q.lower()
    if rng.random() < 0.3:
        q = q.rstrip("?.")
    if spanish and rng.random() < 0.25:
        q = strip_accents(q)
    return q.strip()


def cap(s):
    return s[:1].upper() + s[1:]


def sentence(s):
    s = cap(s.strip())
    return s if s.endswith((".", "!", "?")) else s + "."


EN_DEF = ["What is {w}?", "What does {w} mean?", "What is the meaning of {w}?", "Define {w}.", "What's the definition of {w}?",
          "Meaning of {w}", "What does the word {w} mean?", "{w} meaning", "Explain the word {w}."]
ES_DEF = ["¿Qué significa {w}?", "¿Qué quiere decir {w}?", "Significado de {w}", "¿Cuál es el significado de {w}?",
          "Definición de {w}", "¿Qué significa la palabra {w}?", "Explica la palabra {w}.", "¿Qué es {w}?"]
EN2ES = ["How do you say {w} in Spanish?", "What is {w} in Spanish?", "Translate {w} to Spanish.",
         "What's the Spanish word for {w}?", "{w} in Spanish", "¿Cómo se dice {w} en español?"]
ES2EN = ["¿Cómo se dice {w} en inglés?", "¿Qué significa {w} en inglés?", "Traduce {w} al inglés.",
         "{w} en inglés", "What does {w} mean in English?", "How do you say {w} in English?"]

ES_ONES = ("cero uno dos tres cuatro cinco seis siete ocho nueve diez once doce trece catorce quince dieciséis "
           "diecisiete dieciocho diecinueve veinte veintiuno veintidós veintitrés veinticuatro veinticinco "
           "veintiséis veintisiete veintiocho veintinueve").split()
ES_TENS = {3: "treinta", 4: "cuarenta", 5: "cincuenta", 6: "sesenta", 7: "setenta", 8: "ochenta", 9: "noventa"}


def es_words(n):
    if n < 30:
        return ES_ONES[n]
    if n < 100:
        return ES_TENS[n // 10] + ("" if n % 10 == 0 else " y " + ES_ONES[n % 10])
    return "cien"


def best_synset(wn, word):
    """WordNet's most used sense of a word (SemCor counts), else its first."""
    best, best_n = None, -1
    for s in wn.synsets(word):
        n = sum(l.count() for l in s.lemmas() if l.name().lower() == word)
        if n > best_n:
            best, best_n = s, n
    return best


def build(src, seed=0):
    n_en, n_es, n_tr = SIZE["n_en"], SIZE["n_es"], SIZE["n_tr"]
    says = SIZE["says"]
    import nltk
    from wordfreq import top_n_list
    nltk.data.path.insert(0, os.path.join(src, "nltk"))
    from nltk.corpus import wordnet as wn
    rng = random.Random(seed)
    items = []          # (question, answer, category, group, split)

    def add(cat, templates, w, a, group, spanish=False, n_train=3, test=True):
        ts = rng.sample(templates, min(len(templates), n_train + (1 if test else 0)))
        held = ts.pop() if test else None
        for t in ts:
            items.append((typed(t.format(w=w), rng, spanish), a, cat, group, "train"))
        if held:
            items.append((held.format(w=w), a, cat, group, "test"))

    # English definitions from WordNet, for the most common English words that have one.
    en_top = [w for w in top_n_list("en", 60000) if w.isalpha() and len(w) > 1]
    n = 0
    for w in en_top:
        s = best_synset(wn, w)
        if s is None:
            continue
        add("meaning (en)", EN_DEF, w, sentence(s.definition()), f"en:{w}", test=rng.random() < 0.06)
        n += 1
        if n >= n_en:
            break

    # Spanish definitions from Spanish Wiktionary, written in Spanish.
    es = json.load(open(os.path.join(src, "es_dict.json"), encoding="utf-8"))
    es_rank = {w: i for i, w in enumerate(top_n_list("es", 40000))}
    es_words_ranked = sorted((w for w in es if es[w]["gloss"] and w.isalpha()), key=lambda w: es_rank.get(w, 1e9))
    for w in es_words_ranked[:n_es]:
        g = re.sub(r"\s*\[\d+\]", "", es[w]["gloss"])
        add("meaning (es)", ES_DEF, w, sentence(g), f"es:{w}", spanish=True, test=rng.random() < 0.06)

    # Translations. English to Spanish from MUSE; Spanish to English from Wiktionary, then MUSE.
    en_rank = {w: i for i, w in enumerate(top_n_list("en", 40000))}
    en2es, es2en = {}, {}
    for line in open(os.path.join(src, "muse_en_es.txt"), encoding="utf-8"):
        parts = line.split()
        if len(parts) != 2:
            continue
        e, s = parts
        if e in en_rank and s in es_rank and e.isalpha() and s.isalpha() and e != s:
            en2es.setdefault(e, s)
            es2en.setdefault(s, e)
    for w, v in es.items():
        good = [t for t in v["en"] if t.replace(" ", "").isalpha() and len(t) < 30]
        if good and w in es_rank and w.isalpha() and good[0].lower() != w:
            es2en[w] = good[0]
    for w in sorted(en2es, key=lambda w: en_rank[w])[:n_tr]:
        add("english to spanish", EN2ES, w, en2es[w], f"e2s:{w}", spanish=False, n_train=2, test=rng.random() < 0.08)
    for w in sorted(es2en, key=lambda w: es_rank[w])[:n_tr]:
        add("spanish to english", ES2EN, w, es2en[w], f"s2e:{w}", spanish=True, n_train=2, test=rng.random() < 0.08)

    # Spelling common words, so it learns which letters are inside its tokens.
    for w in [w for w in en_top if w.isascii() and len(w) >= 3][:SIZE["n_spell_en"]]:
        add("spelling (en)", ["How do you spell {w}?", "Spell {w}.", "Spell the word {w}.", "What letters are in {w}?"],
            w, "-".join(w), f"spell:{w}", n_train=2, test=rng.random() < 0.05)
    for w in [w for w in es_rank if w.isalpha() and len(w) >= 3][:SIZE["n_spell_es"]]:
        add("spelling (es)", ["¿Cómo se deletrea {w}?", "Deletrea {w}.", "Deletrea la palabra {w}.", "¿Cómo se escribe {w} letra por letra?"],
            w, "-".join(w), f"deletrea:{w}", spanish=True, n_train=2, test=rng.random() < 0.05)

    # Made-up words, so it learns to say it doesn't know instead of inventing a definition.
    known = set(en_top) | set(es_rank) | set(top_n_list("en", 200000))
    syl = "ba be bi bo bu da de di do du fa fe fi fo ga go gu ka ki ko la le li lo lu ma me mi mo mu na ne ni no " \
          "pa pe pi po ra re ri ro ru sa se si so ta te ti to tu va ve vi vo za zo bl br cr dr fl fr gl gr pl pr tr " \
          "st sk sn sp".split()
    fakes = set()
    while len(fakes) < 3000:
        w = "".join(rng.choice(syl) for _ in range(rng.randint(2, 4))) + rng.choice(["", "x", "n", "r", "s", "t", "p"])
        if w not in known and len(w) >= 4:
            fakes.add(w)
    for i, w in enumerate(sorted(fakes)):
        if i % 2:
            add("unknown words", EN_DEF, w, "I don't know that word.", f"fake:{w}", n_train=2, test=rng.random() < 0.1)
        else:
            add("unknown words", ES_DEF, w, "No conozco esa palabra.", f"fake:{w}", spanish=True, n_train=2,
                test=rng.random() < 0.1)

    # Maths and numbers in Spanish.
    for a in range(31):
        for b in range(31):
            g = f"esmath{a},{b}"
            held = rng.random() < 0.08
            sp = "test" if held else "train"
            for t in rng.sample(["¿Cuánto es {a} más {b}?", "{a} más {b}", "¿Cuánto son {a} más {b}?"], 1):
                items.append((t.format(a=a, b=b), str(a + b), "spanish maths", g, sp))
            if b <= a:
                items.append((rng.choice(["¿Cuánto es {a} menos {b}?", "{a} menos {b}"]).format(a=a, b=b),
                              str(a - b), "spanish maths", g, sp))
            if a <= 12 and b <= 12:
                items.append((rng.choice(["¿Cuánto es {a} por {b}?", "{a} por {b}", "¿Cuánto es {a} x {b}?"]).format(a=a, b=b),
                              str(a * b), "spanish maths", g, sp))
    for n in range(101):
        sp = "test" if rng.random() < 0.1 else "train"
        for t in ["¿Cómo se escribe {n} en letras?", "{n} en letras", "Escribe {n} con letras."]:
            items.append((typed(t.format(n=n), rng, True), es_words(n), "spanish numbers", f"esnum{n}", sp))
        for t in ["¿Qué número es {w}?", "{w} en números"]:
            items.append((typed(t.format(w=es_words(n)), rng, True), str(n), "spanish numbers", f"esnum{n}", sp))

    capitals_es = [("Francia", "París"), ("Alemania", "Berlín"), ("Italia", "Roma"), ("España", "Madrid"),
                   ("Inglaterra", "Londres"), ("Japón", "Tokio"), ("China", "Pekín"), ("Rusia", "Moscú"),
                   ("Canadá", "Ottawa"), ("Estados Unidos", "Washington D. C."), ("México", "Ciudad de México"),
                   ("Brasil", "Brasilia"), ("Argentina", "Buenos Aires"), ("Chile", "Santiago"), ("Perú", "Lima"),
                   ("Colombia", "Bogotá"), ("Venezuela", "Caracas"), ("Ecuador", "Quito"), ("Uruguay", "Montevideo"),
                   ("Paraguay", "Asunción"), ("Cuba", "La Habana"), ("Portugal", "Lisboa"), ("Grecia", "Atenas"),
                   ("Egipto", "El Cairo"), ("India", "Nueva Delhi"), ("Australia", "Canberra"),
                   ("Corea del Sur", "Seúl"), ("Irlanda", "Dublín"), ("Suecia", "Estocolmo"), ("Noruega", "Oslo"),
                   ("Polonia", "Varsovia"), ("Países Bajos", "Ámsterdam"), ("Bélgica", "Bruselas"),
                   ("Austria", "Viena"), ("Suiza", "Berna"), ("Turquía", "Ankara"), ("Marruecos", "Rabat"),
                   ("Kenia", "Nairobi"), ("Guatemala", "Ciudad de Guatemala"), ("Honduras", "Tegucigalpa"),
                   ("Nicaragua", "Managua"), ("Costa Rica", "San José"), ("Panamá", "Ciudad de Panamá"),
                   ("El Salvador", "San Salvador"), ("República Dominicana", "Santo Domingo"),
                   ("Puerto Rico", "San Juan")]
    for c, k in capitals_es:
        add("spanish capitals", ["¿Cuál es la capital de {w}?", "Capital de {w}", "¿Cuál es la capital de {w}",
                                 "¿Qué ciudad es la capital de {w}?", "Dime la capital de {w}."],
            c, k, f"escap:{c}", spanish=True, n_train=3, test=rng.random() < 0.3)

    days_en = "Monday Tuesday Wednesday Thursday Friday Saturday Sunday".split()
    days_es = "lunes martes miércoles jueves viernes sábado domingo".split()
    months_es = "enero febrero marzo abril mayo junio julio agosto septiembre octubre noviembre diciembre".split()
    for seq in (days_es, months_es):
        for i, x in enumerate(seq):
            add("spanish days and months", ["¿Qué viene después del {w}?", "¿Qué día viene después del {w}?" if seq is days_es
                                            else "¿Qué mes viene después de {w}?", "Después de {w}"],
                x, seq[(i + 1) % len(seq)], f"esseq:{x}", spanish=True, n_train=2, test=False)
    for e, s in zip(days_en, days_es):
        add("english to spanish", EN2ES, e, s, f"e2s:{e}", n_train=3, test=False)
        add("spanish to english", ES2EN, s, e, f"s2e:{s}", spanish=True, n_train=3, test=False)

    chat = [
        (["Hi", "Hello", "Hey", "Hi there", "Good morning", "Good evening", "Yo"], "Hey! Ask me what a word means, in English or Spanish."),
        (["Hola", "Buenos días", "Buenas tardes", "Buenas noches", "Qué tal"], "¡Hola! Pregúntame qué significa una palabra, en español o en inglés."),
        (["How are you?", "How are you doing?", "How's it going?"], f"Good. I'm {says} numbers doing my best."),
        (["¿Cómo estás?", "¿Qué tal estás?", "¿Cómo te va?"], f"Bien. Soy {says} de números haciendo lo mejor que pueden."),
        (["What is your name?", "What's your name?", "Who are you?", "What are you?"],
         f"I'm Bit, a {'small' if PARAMS >= 100_000_000 else 'tiny'} AI with {says} parameters."),
        (["¿Cómo te llamas?", "¿Quién eres?", "¿Qué eres?", "¿Cuál es tu nombre?"],
         f"Soy Bit, una IA pequeña con {says} de parámetros."),
        (["Who made you?", "Who built you?", "Who created you?", "Who trained you?"], "Larpbase and Nyx made me."),
        (["¿Quién te hizo?", "¿Quién te creó?", "¿Quién te entrenó?"], "Me hicieron Larpbase y Nyx."),
        (["How many parameters do you have?", "How big are you?", "What size are you?"], f"Exactly {says}."),
        (["¿Cuántos parámetros tienes?", "¿Qué tan grande eres?"], f"Exactamente {says}."),
        (["What can you do?", "What do you know?", "Help", "What can I ask you?"],
         "I can tell you what words mean in English and Spanish, translate words, do simple maths, spell, and answer simple questions."),
        (["¿Qué sabes hacer?", "¿Qué puedes hacer?", "Ayuda", "¿Qué te puedo preguntar?"],
         "Puedo decirte qué significan las palabras en español e inglés, traducir palabras, hacer cuentas sencillas y responder preguntas simples."),
        (["Do you speak Spanish?", "Can you speak Spanish?"], "Sí. I know English and Spanish."),
        (["¿Hablas inglés?", "¿Sabes inglés?"], "Yes. Sé español e inglés."),
        (["Thank you", "Thanks", "Thanks a lot", "Ty"], "You're welcome!"),
        (["Gracias", "Muchas gracias", "Mil gracias"], "¡De nada!"),
        (["Bye", "Goodbye", "See you later", "Good night"], "Bye! Come back soon."),
        (["Adiós", "Hasta luego", "Nos vemos", "Chao"], "¡Adiós! Vuelve pronto."),
        (["Tell me a joke", "Say something funny"], "What did 0 say to 8? Nice belt!"),
        (["Cuéntame un chiste", "Dime algo gracioso"], "¿Qué le dijo el 0 al 8? ¡Bonito cinturón!"),
        (["Are you smart?", "How smart are you?"], "Smart for my size. Ask me what a word means."),
        (["¿Eres inteligente?", "¿Qué tan inteligente eres?"], "Inteligente para mi tamaño. Pregúntame qué significa una palabra."),
    ]
    for qs, a in chat:
        for q in qs:
            items.append((typed(q, rng, spanish="¿" in q or q in ("Hola", "Gracias", "Adiós")), a, "small talk", q, "train"))
            items.append((q, a, "small talk", q, "train"))

    # The smaller Bits' skills, in English.
    sys.path.insert(0, HERE)
    import tiny_qa as tq
    tq.use_size("1m")
    tq.SIZE["says"] = says
    old = tq.build_dataset(seed, extended=True)
    keep = {"comparing": 4000, "addition": 3000, "subtraction": 2000}
    old_tr, old_te = tq.split(old, seed)
    for cat, pairs in old_tr.items():
        if cat == "small talk":
            continue
        pairs = list(pairs)
        rng.shuffle(pairs)
        for q, a in pairs[:keep.get(cat, len(pairs))]:
            if rng.random() < 0.5:
                q = cap(q) + ("?" if q.split()[0] in ("what", "what's", "how", "is", "can", "which", "who", "where", "do", "does", "are") else "")
            items.append((q, a, cat, None, "train"))
    for cat, pairs in old_te.items():
        for q, a in pairs[:60]:
            items.append((q, a, cat, None, "test"))

    # Drop any question that ended up with two different answers.
    answers = {}
    for q, a, *_ in items:
        answers.setdefault(q.lower(), set()).add(a)
    clash = {q for q, s in answers.items() if len(s) > 1}
    items = [it for it in items if it[0].lower() not in clash]
    train = [(q, a, c) for q, a, c, g, s in items if s == "train"]
    test = [(q, a, c) for q, a, c, g, s in items if s == "test"]
    train_q = {q.lower() for q, _, _ in train}
    test = [t for t in test if t[0].lower() not in train_q]
    rng.shuffle(train)
    return train, test, len(clash)


def maths_formats(rng):
    """Sums typed every way people type them: 20+20, 20+20=, 20×20, 20*20, 20x20, 20/4, 20÷4, in English and
    Spanish. Whole number pairs are held out."""
    out = []

    def put(forms, a, b, ans, g, k):
        held = rng.random() < 0.05
        for f in rng.sample(forms, min(k, len(forms))):
            out.append((f.format(a=a, b=b), str(ans), "maths formats", g, "test" if held else "train"))
            if held:
                break

    add = ["{a}+{b}", "{a}+{b}=", "{a} + {b} =", "What is {a}+{b}?", "what's {a}+{b}", "{a}+{b}?", "Whats {a} + {b}",
           "¿Cuánto es {a}+{b}?", "{a} plus {b} equals", "{a}+{b} equals"]
    sub = ["{a}-{b}", "{a}-{b}=", "What is {a}-{b}?", "{a} - {b} =", "¿Cuánto es {a}-{b}?", "{a} minus {b} equals"]
    mul = ["{a}×{b}", "{a}x{b}", "{a}*{b}", "{a} × {b}", "{a}×{b}=", "{a}x{b}=", "What is {a}×{b}?", "What is {a}*{b}?",
           "What's {a}x{b}", "{a} times {b} equals", "¿Cuánto es {a}×{b}?", "¿Cuánto es {a}x{b}?"]
    div = ["{a}/{b}", "{a}÷{b}", "{a}/{b}=", "What is {a}/{b}?", "What is {a} divided by {b}?", "{a} ÷ {b} =",
           "¿Cuánto es {a} entre {b}?", "¿Cuánto es {a}/{b}?"]
    for _ in range(4000):
        a, b = rng.randint(0, 100), rng.randint(0, 100)
        put(add, a, b, a + b, f"fadd{a},{b}", 2)
    for _ in range(2500):
        a = rng.randint(0, 100)
        b = rng.randint(0, a)
        put(sub, a, b, a - b, f"fsub{a},{b}", 2)
    for a in range(21):
        for b in range(21):
            put(mul, a, b, a * b, f"fmul{a},{b}", 3)
    for b in range(1, 13):
        for k in range(13):
            put(div, b * k, b, k, f"fdiv{b * k},{b}", 3)
    return out


WIKI_EN = ["What is {t}?", "Tell me about {t}.", "What do you know about {t}?", "Who or what is {t}?", "Explain {t}."]
WIKI_ES = ["¿Qué es {t}?", "Háblame de {t}.", "¿Qué sabes de {t}?", "¿Quién o qué es {t}?", "Explica {t}."]


def first_sentence(lead):
    for s in re.split(r"(?<=[.!?])\s+(?=[A-ZÁÉÍÓÚÑ¿¡0-9\"(])", lead):
        s = s.strip()
        if 25 <= len(s) <= 260:
            return s
        if len(s) > 260:
            return None
    return None


def wiki_items(path, lang, n_qa, n_text, skip, rng):
    """Questions from Wikipedia's longest articles (their first sentence answers "What is X?"), and their
    opening paragraphs as text to read."""
    import pyarrow.parquet as pq
    rows = pq.read_table(path, columns=["title", "text"]).to_pylist()
    bad = ("List of", "Lists of", "Anexo:", "Wikipedia:", "Category:", "Categoría:")
    good = []
    for r in rows:
        t, text = r["title"].strip(), r["text"]
        if (len(t) > 40 or t.startswith(bad) or "(desambiguación)" in t or "(disambiguation)" in t
                or t.replace(" ", "").isdigit() or t.lower() in skip or "may refer to" in text[:300]
                or "puede referirse a" in text[:300]):
            continue
        good.append((len(text), t, text))
    good.sort(reverse=True)
    items, texts = [], []
    for _, t, text in good:
        if len(items) >= 2 * n_qa:
            break
        lead = text.strip().split("\n")[0].strip()
        fs = first_sentence(lead)
        if not fs:
            continue
        forms = WIKI_EN if lang == "en" else WIKI_ES
        held = rng.random() < 0.03
        cat = f"wikipedia ({lang})"
        for f in rng.sample(forms, 3 if held else 2):
            items.append((typed(f.format(t=t), rng, spanish=lang == "es"), sentence(fs), cat, f"wiki:{lang}:{t}", "train"))
        if held:
            q, a, c, g, _ = items.pop()
            items.append((q, a, c, g, "test"))
        if len(texts) < n_text:
            texts.append(lead[:700])
    return items, texts


def cmd_wiki(args):
    """Continue-training data: half of the original questions, the maths formats, and Wikipedia."""
    rng = random.Random(args.seed + 1)
    t0 = time.time()
    old_train = {json.loads(l)["q"].lower() for l in open(os.path.join(args.init_work, "train.jsonl"), encoding="utf-8")}
    train, test, clashes = build(args.src, seed=args.seed)
    train = [r for r in train if rng.random() < args.keep_old]
    import nltk
    from wordfreq import top_n_list
    nltk.data.path.insert(0, os.path.join(args.src, "nltk"))
    from nltk.corpus import wordnet as wn
    skip_en = {w for w in top_n_list("en", 60000)[:40000] if wn.synsets(w)}
    es = json.load(open(os.path.join(args.src, "es_dict.json"), encoding="utf-8"))
    skip_es = {w for w, v in es.items() if v["gloss"]}
    extra = maths_formats(rng)
    w_en, t_en = wiki_items(os.path.join(args.wiki, "20231101.simple", "train-00000-of-00001.parquet"), "en",
                            args.wiki_en, args.wiki_en_text, skip_en, rng)
    w_es, t_es = wiki_items(os.path.join(args.wiki, "20231101.es", "train-00000-of-00013.parquet"), "es",
                            args.wiki_es, args.wiki_es_text, skip_es, rng)
    for q, a, c, g, sp in extra + w_en + w_es:
        (test if sp == "test" else train).append((q, a, c))
    seen = {}
    for q, a, _ in train:
        seen.setdefault(q.lower(), set()).add(a)
    train = [r for r in train if len(seen[r[0].lower()]) == 1]
    train_q = {q.lower() for q, _, _ in train}
    test = [r for r in test if r[0].lower() not in train_q and r[0].lower() not in old_train]
    rng.shuffle(train)
    texts = t_en + t_es
    with open(os.path.join(args.work, "train.jsonl"), "w", encoding="utf-8") as f:
        for q, a, c in train:
            f.write(json.dumps({"q": q, "a": a, "cat": c}, ensure_ascii=False) + "\n")
        for t in texts:
            f.write(json.dumps({"text": t, "cat": "reading"}, ensure_ascii=False) + "\n")
    with open(os.path.join(args.work, "test.jsonl"), "w", encoding="utf-8") as f:
        for q, a, c in test:
            f.write(json.dumps({"q": q, "a": a, "cat": c}, ensure_ascii=False) + "\n")
    import shutil
    shutil.copy(os.path.join(args.init_work, "tokenizer.json"), os.path.join(args.work, "tokenizer.json"))
    by = {}
    for _, _, c in train:
        by.setdefault(c, [0, 0])[0] += 1
    for _, _, c in test:
        by.setdefault(c, [0, 0])[1] += 1
    print(f"{len(train):,} questions and {len(texts):,} passages to read, {len(test):,} held out, {time.time() - t0:.0f}s")
    for c, (a, b) in sorted(by.items()):
        print(f"  {c:<26}{a:>7,} {b:>6,}")
    for q, a, c in random.Random(2).sample([r for r in train if r[2].startswith(("wiki", "maths f"))], 10):
        print(f"  [{c}] {q!r} -> {a[:100]!r}")


def train_tokenizer(texts):
    from tokenizers import Tokenizer, decoders, models, pre_tokenizers, trainers
    tok = Tokenizer(models.BPE())
    # Every digit is its own token (so "47" is "4" "7" and sums can be worked out), then the GPT-2
    # word rules. llama.cpp's "smollm" pre-tokenizer does the same two steps.
    tok.pre_tokenizer = pre_tokenizers.Sequence([pre_tokenizers.Digits(individual_digits=True),
                                                 pre_tokenizers.ByteLevel(add_prefix_space=False)])
    tok.decoder = decoders.ByteLevel()
    trainer = trainers.BpeTrainer(vocab_size=V, special_tokens=SPECIALS, min_frequency=2,
                                  initial_alphabet=pre_tokenizers.ByteLevel.alphabet(), show_progress=False)
    tok.train_from_iterator(texts, trainer)
    assert tok.get_vocab_size() == V, tok.get_vocab_size()
    assert [tok.token_to_id(s) for s in SPECIALS] == [Q_ID, A_ID, END_ID]
    return tok


def load_tokenizer(work=None):
    from tokenizers import Tokenizer
    if work and os.path.exists(os.path.join(work, "tokenizer.json")):
        return Tokenizer.from_file(os.path.join(work, "tokenizer.json"))
    return Tokenizer.from_file(os.path.join(OUT, "tokenizer.json"))


def cmd_data(args):
    os.makedirs(OUT, exist_ok=True)
    t0 = time.time()
    train, test, clashes = build(args.src, seed=args.seed)
    os.makedirs(OUT, exist_ok=True)
    by = {}
    for _, _, c in train:
        by.setdefault(c, [0, 0])[0] += 1
    for _, _, c in test:
        by.setdefault(c, [0, 0])[1] += 1
    print(f"{len(train):,} training questions, {len(test):,} held out, {len(by)} topics "
          f"({clashes} questions dropped for having two answers), {time.time() - t0:.0f}s")
    for c, (a, b) in sorted(by.items()):
        print(f"  {c:<26}{a:>7,} {b:>6,}")
    tok = train_tokenizer(q + "\n" + a for q, a, _ in train)
    tok.save(os.path.join(OUT, "tokenizer.json"))
    tok.save(os.path.join(args.work, "tokenizer.json"))
    for name, rows in (("train", train), ("test", test)):
        with open(os.path.join(args.work, f"{name}.jsonl"), "w", encoding="utf-8") as f:
            for q, a, c in rows:
                f.write(json.dumps({"q": q, "a": a, "cat": c}, ensure_ascii=False) + "\n")
    lens = [len(tok.encode(q).ids) + len(tok.encode(a).ids) + 3 for q, a, _ in train[:5000]]
    print(f"tokenizer: {tok.get_vocab_size():,} tokens; a question and answer is {np.mean(lens):.0f} tokens on average "
          f"(longest of 5,000: {max(lens)})")
    for q, a, c in random.Random(1).sample(train, 12):
        print(f"  [{c}] {q!r} -> {a!r}")


# ---------------------------------------------------------------------------
# The model
# ---------------------------------------------------------------------------

class RMSNorm(nn.Module):
    def __init__(self):
        super().__init__()
        self.weight = nn.Parameter(torch.ones(D))

    def forward(self, x):
        xf = x.float()
        return (xf * torch.rsqrt(xf.pow(2).mean(-1, keepdim=True) + NORM_EPS)).to(x.dtype) * self.weight


def rope_tables(pos):
    inv = ROPE_BASE ** (-torch.arange(0, HD, 2, dtype=torch.float32, device=pos.device) / HD)
    ang = pos.float()[..., None] * inv
    return ang.cos(), ang.sin()


def rope(x, cos, sin):
    # rotates consecutive pairs (x0, x1), (x2, x3)... the way llama.cpp's llama architecture does
    x1, x2 = x[..., 0::2], x[..., 1::2]
    return torch.stack((x1 * cos - x2 * sin, x1 * sin + x2 * cos), -1).flatten(-2).to(x.dtype)


class Block(nn.Module):
    def __init__(self):
        super().__init__()
        self.attn_norm, self.ffn_norm = RMSNorm(), RMSNorm()
        self.wq, self.wk, self.wv, self.wo = (nn.Linear(D, D, bias=False) for _ in range(4))
        self.gate, self.up = nn.Linear(D, FF, bias=False), nn.Linear(D, FF, bias=False)
        self.down = nn.Linear(FF, D, bias=False)

    def forward(self, x, cos, sin, mask=None, kv=None):
        B, T, _ = x.shape
        h = self.attn_norm(x)
        q, k, v = (m(h).view(B, T, NH, HD).transpose(1, 2) for m in (self.wq, self.wk, self.wv))
        q, k = rope(q, cos, sin), rope(k, cos, sin)
        if kv is not None:
            if "k" in kv:
                k, v = torch.cat([kv["k"], k], 2), torch.cat([kv["v"], v], 2)
            kv["k"], kv["v"] = k, v
        if mask is not None:
            y = F.scaled_dot_product_attention(q, k, v, attn_mask=mask)
        else:
            y = F.scaled_dot_product_attention(q, k, v, is_causal=q.shape[2] == k.shape[2] and q.shape[2] > 1)
        x = x + self.wo(y.transpose(1, 2).reshape(B, T, D))
        h = self.ffn_norm(x)
        return x + self.down(F.silu(self.gate(h)) * self.up(h))


class Bit10M(nn.Module):
    def __init__(self):
        super().__init__()
        self.emb = nn.Embedding(V, D)
        self.blocks = nn.ModuleList(Block() for _ in range(L))
        self.norm = RMSNorm()
        for m in self.modules():
            if isinstance(m, (nn.Linear, nn.Embedding)):
                nn.init.normal_(m.weight, std=0.02)
        for b in self.blocks:   # scaled init for the layers that write into the residual stream
            nn.init.normal_(b.wo.weight, std=0.02 / math.sqrt(2 * L))
            nn.init.normal_(b.down.weight, std=0.02 / math.sqrt(2 * L))

    def forward(self, idx, pos, mask=None, cache=None, return_hidden=False):
        cos, sin = rope_tables(pos)
        cos, sin = cos[:, None], sin[:, None]          # broadcast over heads
        x = self.emb(idx)
        for i, b in enumerate(self.blocks):
            x = b(x, cos, sin, mask, None if cache is None else cache[i])
        x = self.norm(x)
        if return_hidden:       # the caller projects only the positions it grades (saves GPU memory)
            return x
        return x @ self.emb.weight.T                    # output layer shares the token table


def n_params(m):
    return sum(p.numel() for p in m.parameters())


@torch.no_grad()
def answer(model, tok, q, max_new=96):
    ids = [Q_ID] + tok.encode(q.strip()).ids + [A_ID]
    dev = next(model.parameters()).device
    cache = [{} for _ in range(L)]
    logits = model(torch.tensor([ids], device=dev), torch.arange(len(ids), device=dev)[None], cache=cache)[0, -1]
    out, probs = [], []
    for t in range(max_new):
        p = logits.float().softmax(-1)
        i = int(p.argmax())
        if i == END_ID:
            break
        out.append(i)
        probs.append(float(p[i]))
        pos = len(ids) + t
        logits = model(torch.tensor([[i]], device=dev), torch.tensor([[pos]], device=dev), cache=cache)[0, -1]
    return tok.decode(out), (min(probs) if probs else 0.0)


# ---------------------------------------------------------------------------
# Training: questions packed into 256-token rows, each one only seeing itself
# ---------------------------------------------------------------------------

def encode_all(rows, tok):
    qa = [r for r in rows if "q" in r]
    qs = tok.encode_batch([r["q"] for r in qa])
    ans = tok.encode_batch([r["a"] for r in qa])
    out = []
    for q, a in zip(qs, ans):
        x = [Q_ID] + q.ids[:120] + [A_ID]
        y = a.ids[:120] + [END_ID]
        out.append((x, y))
    # Plain text to read: every token is graded. It starts after an <|end|>, in chunks that fit a row.
    for t in tok.encode_batch([r["text"] for r in rows if "text" in r]):
        ids = t.ids
        for i in range(0, len(ids), SEQ - 2):
            out.append(([END_ID], ids[i:i + SEQ - 2] + [END_ID]))
    return out


def pack(examples, rng):
    """Greedy packing into rows of SEQ tokens. Returns token ids, targets (answers only),
    positions that restart at every question, and an example id per token for the mask."""
    order = list(range(len(examples)))
    rng.shuffle(order)
    rows, cur, used = [], [], 0
    for i in order:
        n = len(examples[i][0]) + len(examples[i][1])
        if used + n > SEQ and cur:
            rows.append(cur)
            cur, used = [], 0
        cur.append(i)
        used += n
    if cur:
        rows.append(cur)
    idx = np.full((len(rows), SEQ), END_ID, np.int64)
    tgt = np.full((len(rows), SEQ), -100, np.int64)
    pos = np.zeros((len(rows), SEQ), np.int64)
    seg = np.full((len(rows), SEQ), -1, np.int64)
    for r, members in enumerate(rows):
        o = 0
        for j, i in enumerate(members):
            x, y = examples[i]
            seq = x + y
            n = len(seq)
            idx[r, o:o + n] = seq
            tgt[r, o + len(x) - 1:o + n - 1] = y
            pos[r, o:o + n] = np.arange(n)
            seg[r, o:o + n] = j
            o += n
    return idx, tgt, pos, seg


def batch_mask(seg):
    same = seg[:, :, None] == seg[:, None, :]
    causal = torch.ones(SEQ, SEQ, dtype=torch.bool).tril()
    m = same & causal & (seg[:, :, None] >= 0)
    m |= torch.eye(SEQ, dtype=torch.bool)       # padding rows attend to themselves, keeps softmax finite
    return m[:, None]


def cmd_train(args):
    torch.manual_seed(args.seed)
    torch.set_num_threads(os.cpu_count() or 4)
    rng = random.Random(args.seed)
    tok = load_tokenizer(args.work)
    rows = [json.loads(l) for l in open(os.path.join(args.work, "train.jsonl"), encoding="utf-8")]
    ex = encode_all(rows, tok)
    model = Bit10M()
    assert n_params(model) == PARAMS, n_params(model)
    decay = [p for p in model.parameters() if p.dim() >= 2]
    rest = [p for p in model.parameters() if p.dim() < 2]
    opt = torch.optim.AdamW([{"params": decay, "weight_decay": 0.1}, {"params": rest, "weight_decay": 0.0}],
                            lr=args.lr, betas=(0.9, 0.95))
    start = 0
    ck = os.path.join(args.work, "ckpt.pt")
    if args.init:
        model.load_state_dict(torch.load(args.init, map_location="cpu", weights_only=False)["model"])
        print(f"starting from the weights in {args.init}")
    if args.resume and os.path.exists(ck):
        state = torch.load(ck, map_location="cpu")
        model.load_state_dict(state["model"])
        opt.load_state_dict(state["opt"])
        start = state["step"]
        rng.setstate(state["rng"])
        print(f"resumed at step {start}")
    warm = SIZE["warm"]

    def lr_at(s):
        if s < warm:
            return args.lr * (s + 1) / warm
        return args.lr * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * (s - warm) / max(1, args.steps - warm))))

    toks = sum(len(x) + len(y) for x, y in ex)
    print(f"{len(ex):,} questions, {toks:,} tokens per pass; {args.steps:,} steps of {args.batch} x {SEQ} tokens; "
          f"{n_params(model):,} parameters", flush=True)
    data, at, epoch = None, 0, 0
    t0, run = time.time(), None
    for step in range(start, args.steps):
        if data is None or at + args.batch > len(data[0]):
            data, at = pack(ex, rng), 0
            epoch += 1
        sl = slice(at, at + args.batch)
        at += args.batch
        idx, tgt, pos, seg = (torch.from_numpy(a[sl]) for a in data)
        for g in opt.param_groups:
            g["lr"] = lr_at(step)
        with torch.autocast("cpu", dtype=torch.bfloat16):
            logits = model(idx, pos, mask=batch_mask(seg))
        loss = F.cross_entropy(logits.float().view(-1, V), tgt.view(-1), ignore_index=-100)
        opt.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        opt.step()
        run = loss.item() if run is None else 0.97 * run + 0.03 * loss.item()
        if (step + 1) % 50 == 0:
            el = time.time() - t0
            print(f"  step {step + 1:>5,}/{args.steps:,}  loss {run:.3f}  lr {lr_at(step):.5f}  pass {epoch}  "
                  f"{el / 60:5.1f} min", flush=True)
        if (step + 1) % args.save_every == 0 or step + 1 == args.steps:
            torch.save({"model": model.state_dict(), "opt": opt.state_dict(), "step": step + 1,
                        "rng": rng.getstate()}, ck + ".tmp")
            os.replace(ck + ".tmp", ck)
            print(f"  saved checkpoint at step {step + 1}", flush=True)


def load_model(work):
    model = Bit10M()
    state = torch.load(os.path.join(work, "ckpt.pt"), map_location="cpu")
    model.load_state_dict(state["model"])
    model.eval()
    return model, state["step"]


def cmd_eval(args):
    torch.set_num_threads(args.threads)
    tok = load_tokenizer(args.work)
    model, step = load_model(args.work)
    rows = [json.loads(l) for l in open(os.path.join(args.work, "test.jsonl"), encoding="utf-8")]
    rng = random.Random(1)
    by = {}
    for r in rows:
        by.setdefault(r["cat"], []).append(r)
    report, sims = {}, {}
    t0 = time.time()
    for c, rs in sorted(by.items()):
        rs = rs if len(rs) <= args.per_topic else rng.sample(rs, args.per_topic)
        right, sim = 0, 0.0
        for r in rs:
            a, _ = answer(model, tok, r["q"])
            right += a.strip() == r["a"]
            sim += difflib.SequenceMatcher(None, a.strip().lower(), r["a"].lower()).ratio()
        report[c] = (right, len(rs))
        sims[c] = sim / len(rs)
    tr = sum(r for r, _ in report.values())
    tn = sum(n for _, n in report.values())
    print(f"Held-out questions (step {step}, up to {args.per_topic} per topic): {tr}/{tn} = {100 * tr / tn:.1f}% exact, "
          f"{time.time() - t0:.0f}s")
    for c, (r, n) in sorted(report.items()):
        print(f"  {c:<26}{r:>5}/{n:<5} {100 * r / n:5.1f}%   similarity {100 * sims[c]:5.1f}%")


def cmd_chat(args):
    tok = load_tokenizer(args.work)
    model, step = load_model(args.work)
    print(f"Bit 10M (step {step}). Ask something in English or Spanish. Ctrl+C to quit.")
    while True:
        try:
            q = input("you> ")
        except (EOFError, KeyboardInterrupt):
            print()
            return
        a, sure = answer(model, tok, q)
        print(f"bit> {a}   ({100 * sure:.0f}% sure)")


def cmd_count(args):
    total = 0
    for name, p in Bit10M().named_parameters():
        total += p.numel()
        print(f"{name:<26}{str(tuple(p.shape)):<14}{p.numel():>11,}")
    print(f"{'total':<40}{total:>11,}")


# ---------------------------------------------------------------------------
# GGUF: llama architecture, byte-level BPE ("gpt2") tokenizer, chat template
# ---------------------------------------------------------------------------

# The latest question, and the exchange before it so follow-ups ("and in Spanish?") make sense. The question is read
# from its end: the app puts web search results in front of it. m.content is tested before the role: llama.cpp
# checks whether a template reads the system message, and pastes it into the question if it does not.
HIST_Q, HIST_A, MAX_Q = 300, 400, 4000
CHAT_TEMPLATE = (
    "{%- set ns = namespace(q='', a='', pq='', pa='') -%}"
    "{%- for m in messages -%}{%- if m.content is string -%}"
    "{%- if m.role == 'user' -%}"
    "{%- if ns.q and ns.a -%}{%- set ns.pq = ns.q -%}{%- set ns.pa = ns.a -%}{%- endif -%}"
    "{%- set ns.q = m.content | trim -%}{%- set ns.a = '' -%}"
    "{%- elif m.role == 'assistant' -%}{%- set ns.a = m.content | trim -%}"
    "{%- endif -%}"
    "{%- endif -%}{%- endfor -%}"
    "{%- if ns.pq -%}"
    "{{- '<|q|>' -}}{{- ns.pq[-" + str(HIST_Q) + ":] | trim -}}"
    "{{- '<|a|>' -}}{{- ns.pa[:" + str(HIST_A) + "] | trim -}}{{- '<|end|>' -}}"
    "{%- endif -%}"
    "{{- '<|q|>' -}}{{- ns.q[-" + str(MAX_Q) + ":] | trim -}}"
    "{%- if add_generation_prompt -%}{{- '<|a|>' -}}{%- endif -%}"
)


def chat_prompt(q, prev=None):
    """The text pieces the template above renders: [(kind, text)], kind "q" or "a"; exactly what the app sends."""
    out = []
    if prev and prev[0].strip() and prev[1].strip():
        out += [("q", prev[0].strip()[-HIST_Q:].strip()), ("a", prev[1].strip()[:HIST_A].strip())]
    out.append(("q", q.strip()[-MAX_Q:].strip()))
    return out


def cmd_gguf(args):
    if os.path.isdir(args.gguf_py):
        sys.path.insert(0, args.gguf_py)
    import gguf
    tok = load_tokenizer(args.work)
    model, step = load_model(args.work)
    sd = {k: v.float().numpy() for k, v in model.state_dict().items()}
    spec = json.loads(tok.to_str())
    vocab = spec["model"]["vocab"]
    tokens = [None] * V
    for t, i in vocab.items():
        tokens[i] = t
    for s in spec["added_tokens"]:
        tokens[s["id"]] = s["content"]
    assert all(t is not None for t in tokens)
    merges = [m if isinstance(m, str) else " ".join(m) for m in spec["model"]["merges"]]

    w = gguf.GGUFWriter(args.out, "llama")
    w.add_name(SIZE["name"])
    w.add_description(f"A {SIZE['says']}-parameter English and Spanish word-meaning model.")
    ftype = {"f16": gguf.LlamaFileType.MOSTLY_F16, "q8": gguf.LlamaFileType.MOSTLY_Q8_0,
             "q8q5": gguf.LlamaFileType.MOSTLY_Q5_0}[args.quant]
    w.add_file_type(ftype)
    w.add_context_length(32768)   # rotary positions: no table to run past; prompts are one short question
    w.add_embedding_length(D)
    w.add_block_count(L)
    w.add_feed_forward_length(FF)
    w.add_head_count(NH)
    w.add_head_count_kv(NH)
    w.add_rope_dimension_count(HD)
    w.add_rope_freq_base(ROPE_BASE)
    w.add_layer_norm_rms_eps(NORM_EPS)
    w.add_vocab_size(V)
    w.add_tokenizer_model("gpt2")
    w.add_tokenizer_pre("smollm")
    w.add_token_list(tokens)
    w.add_token_types([gguf.TokenType.CONTROL if i < len(SPECIALS) else gguf.TokenType.NORMAL for i in range(V)])
    w.add_token_merges(merges)
    w.add_bos_token_id(Q_ID)
    w.add_eos_token_id(END_ID)
    w.add_eot_token_id(END_ID)
    w.add_add_bos_token(False)
    w.add_add_eos_token(False)
    w.add_chat_template(CHAT_TEMPLATE)

    Q = gguf.GGMLQuantizationType

    def put(name, a, ffn=False):
        """Norms stay float32. Matrices are F16, or with --quant q8 all Q8_0, or with q8q5 the
        feed-forward matrices Q5_0 and the rest Q8_0 (keeps a 100M file under GitHub's 100 MB)."""
        if a.ndim == 1:
            w.add_tensor(name, a)
        elif args.quant == "f16":
            w.add_tensor(name, a.astype(np.float16))
        else:
            qt = Q.Q5_0 if (ffn and args.quant == "q8q5") else Q.Q8_0
            w.add_tensor(name, gguf.quants.quantize(a, qt), raw_dtype=qt)

    put("token_embd.weight", sd["emb.weight"])
    names = {"attn_norm": "attn_norm", "ffn_norm": "ffn_norm", "wq": "attn_q", "wk": "attn_k", "wv": "attn_v",
             "wo": "attn_output", "gate": "ffn_gate", "up": "ffn_up", "down": "ffn_down"}
    for i in range(L):
        for ours, theirs in names.items():
            put(f"blk.{i}.{theirs}.weight", sd[f"blocks.{i}.{ours}.weight"], ffn=ours in ("gate", "up", "down"))
    w.add_tensor("output_norm.weight", sd["norm.weight"])
    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(f"Wrote {args.out} ({os.path.getsize(args.out) / 1e6:.1f} MB, {args.quant}) from step {step}")


def main():
    ap = argparse.ArgumentParser(description="Bit 10M: English and Spanish meanings in 10,000,000 parameters.")
    ap.add_argument("mode", choices=["data", "wiki", "train", "eval", "chat", "gguf", "count"])
    ap.add_argument("--src", help="folder with the downloaded sources (data)")
    ap.add_argument("--work", default=os.path.join(HERE, "bit10m-work"), help="question files and checkpoints")
    ap.add_argument("--size", choices=sorted(SIZES), default="10m")
    ap.add_argument("--steps", type=int, help="default depends on --size")
    ap.add_argument("--batch", type=int, help="default depends on --size")
    ap.add_argument("--lr", type=float, help="default depends on --size")
    ap.add_argument("--save-every", type=int, default=300)
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--init", help="train: start from this checkpoint's weights (fresh optimizer and schedule)")
    ap.add_argument("--init-work", help="wiki: the work folder of the model being continued")
    ap.add_argument("--wiki", help="wiki: folder holding the Wikipedia parquet files")
    ap.add_argument("--keep-old", type=float, default=0.5, help="wiki: share of the original questions to keep")
    ap.add_argument("--wiki-en", type=int, default=25000)
    ap.add_argument("--wiki-es", type=int, default=20000)
    ap.add_argument("--wiki-en-text", type=int, default=15000)
    ap.add_argument("--wiki-es-text", type=int, default=12000)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--per-topic", type=int, default=100)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--out", help="GGUF path (default bit-10m.gguf or bit-100m.gguf)")
    ap.add_argument("--quant", choices=["f16", "q8", "q8q5"], default="f16", help="GGUF weight format")
    ap.add_argument("--gguf-py", default=os.path.join(HERE, "..", "third_party", "llama.cpp", "gguf-py"))
    args = ap.parse_args()
    use_size(args.size)
    for k in ("steps", "batch", "lr"):
        if getattr(args, k) is None:
            setattr(args, k, SIZE[k])
    args.out = args.out or os.path.join(HERE, SIZE["gguf"])
    os.makedirs(args.work, exist_ok=True)
    {"data": cmd_data, "wiki": cmd_wiki, "train": cmd_train, "eval": cmd_eval, "chat": cmd_chat, "gguf": cmd_gguf,
     "count": cmd_count}[args.mode](args)


if __name__ == "__main__":
    main()
