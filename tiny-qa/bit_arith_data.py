"""Arithmetic and "I don't know" examples for Bit, made by code, so every answer is checked.

Arithmetic: big-number addition and subtraction (where small models lose track of the digits, e.g. answering
1000000000+20000000 with 1200000000), multiplication with the working shown, exact division, percentages and decimals,
asked the ways people ask in chat (bare "a+b", "what is a plus b", Spanish). Answers write the numbers with thousands
separators and show the working in one or two lines, so they stay short whether thinking is on or off.

"I don't know": questions about people, places, books and events that do not exist (names built from random
syllables), answered by saying it does not know them instead of making something up.

    python3 bit_arith_data.py OUT_JSONL [N_ARITH] [N_UNKNOWN]
"""
import json
import random
import sys
from fractions import Fraction


def f(n):
    """1020000000 -> 1,020,000,000 (and decimals kept as they are)."""
    if isinstance(n, Fraction):
        n = float(n)
    if isinstance(n, float):
        if n == int(n):
            n = int(n)
        else:
            s = f"{n:,.6f}".rstrip("0").rstrip(".")
            return s
    return f"{n:,}"


def big(rnd):
    """A number of the kind people type: round ones (1000000000, 20000000, 350000) or arbitrary, 2 to 13 digits."""
    d = rnd.randint(2, 13)
    if rnd.random() < 0.5:
        lead = rnd.choice([1, 2, 3, 4, 5, 6, 7, 8, 9, 12, 15, 25, 45, 75, 120, 250])
        return lead * 10 ** max(0, d - len(str(lead)))
    return rnd.randint(10 ** (d - 1), 10 ** d - 1)


def ask(rnd, a, op, b, es=False):
    sym = {"+": ["+", " + ", " plus "], "-": ["-", " - ", " minus "], "*": ["*", " * ", " x ", " × ", " times "],
           "/": ["/", " / ", " ÷ ", " divided by "]}[op]
    s = rnd.choice(sym)
    raw = rnd.random() < 0.5
    A, B = (str(a), str(b)) if raw else (f(a), f(b))
    expr = f"{A}{s}{B}"
    if es:
        return rnd.choice([f"¿Cuánto es {expr}?", f"Calcula {expr}", expr])
    return rnd.choice([expr, f"{expr}?", f"What is {expr}?", f"what's {expr}", f"Calculate {expr}.",
                       f"Can you work out {expr}?", f"{expr} =", f"How much is {expr}?"])


def arith(rnd):
    k = rnd.random()
    es = rnd.random() < 0.12
    if k < 0.35:                                         # addition
        a, b = big(rnd), big(rnd)
        return ask(rnd, a, "+", b, es), f"{f(a)} + {f(b)} = {f(a + b)}"
    if k < 0.6:                                          # subtraction
        a, b = big(rnd), big(rnd)
        if rnd.random() < 0.8 and b > a:
            a, b = b, a
        return ask(rnd, a, "-", b, es), f"{f(a)} − {f(b)} = {f(a - b)}"
    if k < 0.8:                                          # multiplication, with the working
        a = rnd.randint(12, 99999)
        b = rnd.randint(2, 999) if rnd.random() < 0.7 else rnd.choice([10, 100, 1000, 25, 50, 1000000])
        q = ask(rnd, a, "*", b, es)
        if b < 10 or b in (10, 100, 1000, 1000000):
            return q, f"{f(a)} × {f(b)} = {f(a * b)}"
        hi, lo = b - b % 10 ** (len(str(b)) - 1), b % 10 ** (len(str(b)) - 1)
        if lo == 0:
            return q, f"{f(a)} × {f(b)} = {f(a * b)}"
        return q, (f"{f(a)} × {f(b)} = {f(a)} × {f(hi)} + {f(a)} × {f(lo)} = {f(a * hi)} + {f(a * lo)} = "
                   f"{f(a * b)}")
    if k < 0.9:                                          # exact division
        b = rnd.randint(2, 999)
        c = rnd.randint(2, 99999)
        return ask(rnd, b * c, "/", b, es), f"{f(b * c)} ÷ {f(b)} = {f(c)} (check: {f(b)} × {f(c)} = {f(b * c)})"
    if k < 0.96:                                         # percentages
        p = rnd.choice([1, 2, 5, 10, 12, 15, 20, 25, 30, 40, 50, 75, 8, 18, 35])
        n = rnd.choice([rnd.randint(10, 5000) * 10, rnd.randint(100, 999999)])
        v = Fraction(p, 100) * n
        q = (f"¿Cuánto es el {p}% de {f(n)}?" if es else
             rnd.choice([f"What is {p}% of {f(n)}?", f"{p}% of {n}", f"Calculate {p} percent of {f(n)}."]))
        return q, f"{p}% of {f(n)} = {f(Fraction(p, 100))} × {f(n)} = {f(v)}"
    a = round(rnd.uniform(0.1, 9999), rnd.choice([1, 2]))      # decimals
    b = round(rnd.uniform(0.1, 999), rnd.choice([1, 2]))
    op = rnd.choice(["+", "-"])
    v = Fraction(str(a)) + (Fraction(str(b)) if op == "+" else -Fraction(str(b)))
    return ask(rnd, a, op, b, es), f"{f(a)} {'+' if op == '+' else '−'} {f(b)} = {f(v)}"


SYL = ["var", "no", "leth", "quis", "by", "dru", "ven", "mark", "kel", "va", "ro", "zan", "thi", "mor", "pel", "gra",
       "vix", "ul", "dor", "sen", "bra", "tok", "lin", "fes", "ka", "ru", "mi", "xo", "bel", "tan", "or", "eth", "ny"]


def name(rnd, parts=(2, 3)):
    return "".join(rnd.choice(SYL) for _ in range(rnd.randint(*parts))).capitalize()


def unknown(rnd):
    es = rnd.random() < 0.15
    kind = rnd.choice(["person", "person", "place", "book", "event", "company", "element"])
    p, s = name(rnd), name(rnd)
    if kind == "person":
        who = f"{p} {s}"
        role = rnd.choice(["the physicist", "the novelist", "the footballer", "the 19th-century painter", "the senator",
                           "the inventor", "the singer"])
        q = (f"¿Quién es {who}?" if es else rnd.choice([f"Who is {who}?", f"Who was {who}, {role}?",
                                                        f"Tell me about {who}.", f"What is {who} famous for?"]))
        thing = who
    elif kind == "place":
        thing = f"{p}{rnd.choice(['burg', 'ville', 'stad', 'ia', 'or'])}"
        q = rnd.choice([f"What is the capital of {thing}?", f"Where is {thing}?", f"What is the population of {thing}?"])
    elif kind == "book":
        thing = f"The {p} of {s}"
        q = rnd.choice([f"Who wrote '{thing}'?", f"Summarise the book '{thing}'.", f"When was '{thing}' published?"])
    elif kind == "event":
        thing = f"the Treaty of {p}"
        q = rnd.choice([f"When was {thing} signed?", f"What did {thing} decide?", f"Who signed {thing}?"])
    elif kind == "company":
        thing = f"{p}{rnd.choice(['tek', 'corp', 'soft', 'labs'])}"
        q = rnd.choice([f"Who founded {thing}?", f"What does {thing} make?", f"How much is {thing} worth?"])
    else:
        thing = f"{p}ium"
        q = rnd.choice([f"What is the atomic number of {thing}?", f"What are the properties of {thing}?"])
    if es:
        a = (f"No tengo información fiable sobre {thing}. No lo conozco, así que no quiero inventarme datos. Puede que "
             f"sea muy poco conocido, que esté mal escrito o que no exista. Si me das más contexto o activas la "
             f"búsqueda web, te ayudo.")
    else:
        a = rnd.choice([
            f"I don't know of {thing}, so I can't give you reliable details, and I'd rather not make them up. It may "
            f"be very obscure, spelled differently, or not exist. If you can give me more context, or turn on web "
            f"search, I can help.",
            f"I'm not aware of {thing}. I don't have reliable information about it, so I won't guess. Could it be "
            f"spelled differently? With web search on, I can look it up.",
        ])
    return q, a


def build(out, n_arith=3000, n_unknown=400):
    rnd = random.Random(23)
    rows = []
    for i in range(n_arith):
        q, a = arith(rnd)
        if i % 2:      # asked with thinking off
            rows.append({"kind": "arith", "src": "arith", "q": q, "a": a, "off": True})
        else:          # auto mode: short enough to answer straight away, working shown in the answer
            rows.append({"kind": "arith", "src": "arith", "q": q, "a": "<think></think>" + a})
    for i in range(n_unknown):
        q, a = unknown(rnd)
        rows.append({"kind": "unknown", "src": "unknown", "q": q, "a": "<think></think>" + a})
    rnd.shuffle(rows)
    with open(out, "w", encoding="utf-8") as fh:
        for r in rows:
            fh.write(json.dumps(r, ensure_ascii=False) + "\n")
    print(f"{n_arith} arithmetic + {n_unknown} don't-know examples -> {out}")


if __name__ == "__main__":
    build(sys.argv[1], *(int(x) for x in sys.argv[2:4]))
