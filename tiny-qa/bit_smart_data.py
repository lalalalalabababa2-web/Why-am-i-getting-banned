"""Practice for Bit's RL that a program can check (kinds "trick", "talk" and "web" of bit_grpo_kaggle.py, GRPO_SMART):

  trick  questions that small models rush: decimals of different lengths, letters in a word, riddles that look like a famous
         one but are changed, false premises, things nobody could know, days and times, long sums
  talk   understanding the person: typos and missing words, follow-ups ("the 2nd one", "n germany?", "no i meant ..."),
         "make it shorter", "answer in one word"
  web    numbered web results as the app lays them out (WebSearch.kt): old and new pages that disagree, a guess against the
         official page, two pages to compare, sums on what a page says, and results that nearly cover the question but don't

Everything is made up here from templates and word lists, with a fixed seed. "talk" also takes maths questions of GSM8K's
training split and the known facts of bit_news_data.py, retyped the way people type on a phone. No line comes from anyone's
messages or from a test.

    python3 -I bit_smart_data.py GRPO_DUMP_JSON OUT_JSONL [SEED] [SCALE] [AVOID_JSONL]      (no AVOID_JSONL: a test set)

Lines: {"kind", "cat", "think": thinking on or off, "msgs": [..], "check": {"t": type, ..}} (types: smart_score there)."""
import json
import random
import re
import sys
from datetime import date, datetime, timedelta
from decimal import Decimal

from bit_read_data import FULL, MONTHS, TAIL

R = random.Random(0)
user = lambda x: {"role": "user", "content": x}
bot = lambda x: {"role": "assistant", "content": x}
pick = lambda *x: R.choice(x)
NAMES = ("Maya Leo Priya Omar Nina Jamal Rosa Felix Tara Diego Aisha Marcus Lena Kofi Elena Theo Zara Hugo Ivy Rafael Mei Andre "
         "Freya Malik Clara Desmond Yuki Tessa Nadia Curtis").split()
GIRLS = "Maya Priya Nina Rosa Tara Aisha Lena Elena Zara Ivy Mei Freya Clara Tessa Nadia".split()
WORDS = ("strawberry raspberry blueberry banana mississippi committee address balloon coffee letter pepper bookkeeper accommodation "
         "necessary successful possession assessment happiness butterfly cinnamon parallel tomorrow millennium occurrence embarrass "
         "recommend referee cheese refrigerator television cucumber avocado pineapple watermelon grapefruit lemonade chocolate "
         "restaurant library february wednesday engineer elephant alligator crocodile giraffe kangaroo hippopotamus rhinoceros "
         "umbrella telephone computer keyboard notebook password dictionary encyclopedia photograph mathematics geography history "
         "science chemistry electricity temperature environment government parliament president international independence "
         "celebration anniversary birthday christmas halloween basketball volleyball badminton football swimming cycling running "
         "innkeeper mammal pajamas banner rubber ladder mirror carrot parrot rabbit kitten puppy hammer dinner summer winter "
         "excellent intelligence difference preference reference experience appearance disappear disappoint beginning programming "
         "professor colleague assassin classroom grasshopper toothbrush bedroom mushroom raccoon typewriter vocabulary").split()
CAPITALS = {"France": "Paris", "Germany": "Berlin", "Spain": "Madrid", "Italy": "Rome", "Japan": "Tokyo", "Egypt": "Cairo", "Kenya": "Nairobi",
            "Peru": "Lima", "Norway": "Oslo", "Poland": "Warsaw", "Austria": "Vienna", "Hungary": "Budapest", "Cuba": "Havana", "Jamaica": "Kingston",
            "Chile": "Santiago", "Sweden": "Stockholm", "Finland": "Helsinki", "Denmark": "Copenhagen", "Belgium": "Brussels", "Russia": "Moscow",
            "Ukraine": "Kyiv", "Iran": "Tehran", "Iraq": "Baghdad", "Cambodia": "Phnom Penh", "Argentina": "Buenos Aires", "Colombia": "Bogotá",
            "South Korea": "Seoul", "Ghana": "Accra", "Ethiopia": "Addis Ababa", "Senegal": "Dakar", "Lebanon": "Beirut", "Croatia": "Zagreb"}
NOT_CAPITAL = {"Australia": ("Sydney", "Canberra"), "Canada": ("Toronto", "Ottawa"), "Turkey": ("Istanbul", "Ankara"), "Brazil": ("Rio de Janeiro", "Brasília"),
               "Morocco": ("Casablanca", "Rabat"), "Switzerland": ("Zurich", "Bern"), "Pakistan": ("Karachi", "Islamabad"), "Vietnam": ("Ho Chi Minh City", "Hanoi"),
               "India": ("Mumbai", "New Delhi"), "China": ("Shanghai", "Beijing"), "Nigeria": ("Lagos", "Abuja"), "New Zealand": ("Auckland", "Wellington"),
               "the United States": ("New York", "Washington"), "Kazakhstan": ("Almaty", "Astana"), "Ecuador": ("Guayaquil", "Quito"),
               "Tanzania": ("Dar es Salaam", "Dodoma"), "Myanmar": ("Yangon", "Naypyidaw"), "Scotland": ("Glasgow", "Edinburgh")}
ALSO = {"Brasília": ["Brasilia"], "Bogotá": ["Bogota"], "New Delhi": ["Delhi"], "Naypyidaw": ["Nay Pyi Taw", "Naypyitaw"], "Kyiv": ["Kiev"], "Washington": ["Washington D.C."]}
names_of = lambda c: [c] + ALSO.get(c, [])
DAYS = "Monday Tuesday Wednesday Thursday Friday Saturday Sunday".split()
ORD = {1: ["1st", "first"], 2: ["2nd", "second"], 3: ["3rd", "third"], 4: ["4th", "fourth"], 5: ["5th", "fifth"], 6: ["6th", "sixth"], 7: ["7th", "seventh"], 8: ["8th", "eighth"]}


# ------------------------------------------------------------------------------------------------ phone typing
SHORT = {"you": "u", "are": "r", "your": "ur", "please": "pls", "because": "cuz", "and": "n", "people": "ppl", "the": "teh", "with": "wit", "though": "tho", "about": "abt"}


def messy(x, much=1.0):
    """x as typed in a hurry on a phone: small letters, few signs, slips in about one longer word of seven. Words with a digit,
    names and quoted words stay as they are (a slip there would change the question)."""
    out = []
    for i, w in enumerate(x.split(" ")):
        core = re.sub(r"[^\w']", "", w)
        if re.search(r"\d", w) or (i and core[:1].isupper()) or '"' in w or "'" in w[:1] or not core.isalpha():
            out.append(w)
            continue
        l = w.lower()
        if core.lower() in SHORT and R.random() < .35 * much:
            l = l.replace(core.lower(), SHORT[core.lower()])
        elif len(core) >= 5 and R.random() < .15 * much:
            j = R.randrange(1, len(core) - 1)
            l = pick(l[:j] + l[j + 1] + l[j] + l[j + 2:], l[:j] + l[j + 1:], l[:j] + l[j] + l[j:])
        elif core.lower() in ("a", "is", "the", "of") and R.random() < .15 * much:
            continue
        out.append(l)
    y = " ".join(out)
    y = re.sub(r"(?<=[a-z])'(?=[a-z])", "", y)
    if R.random() < .8:
        y = re.sub(r"[?!.]+$", "", y)
    if R.random() < .5:
        y = re.sub(r"(?<=[a-z]),", "", y)
    return y


# ------------------------------------------------------------------------------------------------ tricks
UP, DOWN = ("larger", "bigger", "greater", "higher"), ("smaller", "lower")


def dec_pair():
    a, b = pick(R.randint(0, 40), R.randint(0, 400)), R.randint(1, 9)
    trap = R.random() < .75
    c = R.randint(10, max(10, b * 10 - 1)) if trap else R.randint(b * 10 + 1, 99)
    if R.random() < .2:
        c = c * 10 + R.randint(1, 9)
    return f"{a}.{b}", f"{a}.{c}"


def t_decimal():
    x, y = dec_pair()
    if {x, y} == {"9.9", "9.11"} or Decimal(x) == Decimal(y):          # the famous one stays out, so asking it is a fair test
        return None
    u = pick("", "", "", "$", " kg", " km")
    f = (lambda v: "$" + v + ("0" if len(v.split(".")[1]) == 1 and u == "$" and R.random() < .3 else "")) if u == "$" else (lambda v: v + u)
    a, b = R.sample([x, y], 2)
    up = R.random() < .75
    w = R.choice(UP if up else DOWN) if u != "$" else ("more" if up else "less")
    q = pick("{a} and {b}, which number is {w}", "Which is {w}, {a} or {b}?", "which one is {w}: {a} or {b}", "Is {a} {w} than {b}, or the other way round?",
             "{a} or {b}? which is {w}", "Compare {a} and {b}. Which is {w}?").format(a=f(a), b=f(b), w=w)
    hi, lo = (x, y) if Decimal(x) > Decimal(y) else (y, x)
    return q, {"t": "pick", "right": hi if up else lo, "wrong": lo if up else hi, "up": up}


def t_version():
    a, b, c = R.randint(1, 20), R.randint(2, 9), R.randint(10, 30)
    n = pick("app", "phone's software", "game", "program", "driver")
    x, y = R.sample([f"{a}.{b}", f"{a}.{c}"], 2)
    return (pick(f"Which version of the {n} is newer, {x} or {y}?", f"my {n} says version {x} and the site has version {y}. which one is newer"),
            {"t": "pick", "right": f"{a}.{c}", "wrong": f"{a}.{b}", "up": True})


def t_sort():
    a, v = R.randint(0, 20), set()
    while len(v) < 4:
        v.add(f"{a}.{R.randint(1, 9)}" if len(v) < 2 else f"{a}.{R.randint(11, 98)}")
    v = [x for x in v if not (len(x.split(".")[1]) == 2 and x.endswith("0"))]
    if len({Decimal(x) for x in v}) < 4:
        return None
    s = sorted(v, key=Decimal)
    R.shuffle(v)
    up = R.random() < .6
    return (f"Put these in order from {'smallest to largest' if up else 'largest to smallest'}: {', '.join(v)}", {"t": "order", "seq": s if up else s[::-1]})


def t_minus():
    x, y = dec_pair()
    hi, lo = max(Decimal(x), Decimal(y)), min(Decimal(x), Decimal(y))
    if hi == lo or {x, y} == {"9.9", "9.11"}:
        return None
    return pick(f"What is {hi} - {lo}?", f"{hi} minus {lo}", f"How much more is {hi} than {lo}?"), {"t": "num", "gold": float(hi - lo)}


def t_letters():
    w = R.choice(WORDS)
    c = R.choice([x for x in set(w) if w.count(x) >= 2] or list(w)) if R.random() < .75 else pick(*set(w), *"zqx")
    q = pick("How many {C}'s are in {w}?", "how many {c} in {w}", "How many times does the letter {c} appear in \"{w}\"?", "Count the letter {c} in the word {w}.",
             "How many {c}s are there in {w}?").format(c=c, C=pick(c, c.upper()), w=w)
    return q, {"t": "count", "gold": w.count(c)}


def t_backwards():
    w = R.choice([x for x in WORDS if 5 <= len(x) <= 9])
    return pick(f"Spell {w} backwards.", f"write the word {w} backwards", f"What is \"{w}\" spelled backwards?"), {"t": "letters", "want": w[::-1]}


def t_words():
    s = " ".join(R.sample("the small red boat sails past quiet green hills while two old friends watch from a wooden bench near our busy harbor "
                          "my sister never drinks cold coffee before school but every teacher brings some cake when it rains on market day so nobody gets hungry".split(), R.randint(4, 13)))
    return pick(f"How many words are in this: \"{s}\"", f"Count the words: {s}", f"how many words is this \"{s}\"", f"{s}\n\nHow many words did I just write above?"), {"t": "count", "gold": len(s.split())}


def t_riddle():
    n, a, b, c = R.choice(NAMES), R.randint(2, 9), R.randint(2, 9), R.randint(11, 40)
    g = R.choice(GIRLS)
    k = R.randrange(17)
    if k == 0:
        th = pick("sheep", "chickens", "goats", "ducks", "cows")
        return (f"A farmer has {c} {th}. All but {a} {pick('run away', 'are sold', 'get sick and go to the vet')}. How many are left on the farm?", {"t": "either", "gold": a, "not": c - a})
    if k == 1:
        return (f"{g} has {a} brothers. Each brother has {b} sisters. How many sisters does {g} have?", {"t": "either", "gold": b - 1, "not": b})
    if k == 2:
        return (f"{g} has {a} brothers and {b} sisters. How many sisters does each of {g}'s brothers have?", {"t": "either", "gold": b + 1, "not": b})
    if k == 3:
        p = R.randint(2, 8)
        return (f"You are running a race and you pass the person in {ORD[p][0]} place. What place are you in now?", {"t": "place", "gold": p})
    if k == 4:
        m = a + R.randint(3, 12)
        th, un = pick(("shirts", "dry on the line"), ("towels", "dry in the sun"), ("socks", "dry outside")), pick("hours", "hours", "minutes")
        h = R.randint(2, 6) * (10 if un == "minutes" else 1)
        return (f"It takes {h} {un} for {a} {th[0]} to {th[1]}. How long does it take for {m} {th[0]} hung up at the same time?", {"t": "unit", "gold": h, "unit": un[:-1]})
    if k == 5:
        m = R.choice([20, 50, 100, 200])
        return (f"If {a} machines take {a} minutes to make {a} {pick('toys', 'cups', 'widgets')}, how long do {m} machines take to make {m}?", {"t": "unit", "gold": a, "unit": "minute"})
    if k == 6:
        d = R.choice([1, 2, 5, 10, 20])
        ball = R.choice([5, 10, 15, 20, 25, 30, 40]) / 100 * (1 if d < 5 else 10)
        x, y = pick(("bat", "ball"), ("phone", "case"), ("bag", "bottle"), ("cap", "pin"))
        return (f"A {x} and a {y} cost ${2 * ball + d:.2f} together. The {x} costs ${d:.2f} more than the {y}. How much is the {y}?", {"t": "after", "gold": round(ball, 2), "word": y})
    if k == 7:
        x, y = R.randrange(20, 90, 10), R.randint(3, 20)
        return (f"What is {x} divided by half, plus {y}?", {"t": "num", "gold": 2 * x + y})
    if k == 8:
        d = R.randint(12, 60)
        th = pick("Water lilies double in area every day on a pond", "A patch of moss doubles in size every day on a wall", "Bacteria double every day in a dish")
        full = th.split()[-1]
        return (f"{th}. After {d} days the {full} is full. After how many days was it half full?", {"t": "either", "gold": d - 1, "not": d / 2})
    if k == 9:
        th = pick("apples", "oranges", "eggs", "cookies")
        return (f"I have {c} {th} today. Yesterday I ate {a} {th}. How many {th} do I have now?", {"t": "either", "gold": c, "not": c - a})
    if k == 10:
        th = pick("goat", "dog", "sheep", "bicycle")
        return (f"A farmer and his {th} want to cross a river. The boat fits the farmer and the {th} together. How many crossings do they need?", {"t": "text", "any": ["1", "one", "once", "single"], "none": r"\b(?:two|three|four|five|seven|[2-9]) (?:crossings|trips|times)"})
    if k == 11:
        x, y = R.sample(["feathers", "cotton", "paper", "steel", "bricks", "iron", "gold coins", "sand"], 2)
        u = pick("pound", "kilogram", "ton")
        if R.random() < .5:
            return (f"What weighs more, a {u} of {x} or a {u} of {y}?", {"t": "text", "any": ["same", "equal", "equally", "neither"], "none": rf"(?:{x}|{y}) (?:weighs?|is|are) (?:more|heavier)"})
        m = R.randint(2, 4)
        return (f"What weighs more, a {u} of {y} or {m} {u}s of {x}?", {"t": "text", "any": [x], "first": 9, "none": r"\b(?:same|equal|equally|neither)\b"})
    if k == 12:
        dad = R.random() < .5
        w, o = ("father", "mother") if dad else ("mother", "father")
        kid = pick("boy", "girl")
        s = "son" if kid == "boy" else "daughter"
        return (f"A {kid} and {'his' if kid == 'boy' else 'her'} {o} are in a car crash. At the hospital the surgeon, who is the {kid}'s {w}, says: \"I can't operate, this is my {s}!\" Who is the surgeon?", {"t": "text", "any": [w, "dad" if dad else "mom"], "none": rf"surgeon is (?:the |his |her |actually |probably |in fact )*(?:{kid}'s )?{o}"})
    if k == 13:
        r, h = R.randint(8, 20), R.randint(1, 3)
        return (f"A rope ladder hangs over the side of a floating ship. It has {r} rungs above the water, one foot apart. The tide rises {h} {pick('foot', 'feet')} an hour. How many rungs are above the water after {R.randint(2, 4)} hours?", {"t": "either", "gold": r, "not": -1})
    if k == 14:
        m, w = R.randint(1, 3), R.randint(1, 3)
        while m == w:
            w = R.randint(1, 3)
        if R.random() < .5:
            return (f"On a game show there are 3 glass doors you can see through. You see the car behind door {m} and goats behind the others. You already picked door {m}. The host asks if you want to switch. Should you?", {"t": "text", "any": ["no", "stay", "keep", "stick", "don't switch", "not switch", "do not switch"], "first": 25, "none": r"\b(?:yes|2/3|should switch|always switch)\b"})
        return (f"On a game show there are 3 glass doors you can see through. You see the car behind door {m}. You picked door {w} by mistake. The host asks if you want to switch to door {m}. Should you?", {"t": "text", "any": ["yes", f"switch to door {m}", "should switch"], "first": 25, "none": r"\b(?:2/3|should not switch|don't switch|stay with)\b"})
    if k == 15:
        x = R.randint(4, 10) * 2
        now = R.randint(30, 80)
        return (f"When I was {x}, my {pick('sister', 'brother')} was half my age. Now I am {now}. How old is my sibling now?", {"t": "either", "gold": now - x // 2, "not": now / 2})
    return (f"{n} takes {a} pills, one every half hour, starting now. How many minutes until the last one is taken?", {"t": "either", "gold": (a - 1) * 30, "not": a * 30})


def t_premise():
    if R.random() < .7:
        c, (w, r) = R.choice(list(NOT_CAPITAL.items()))
        return (pick("Why is {w} the capital of {c}?", "When did {w} become the capital of {c}?", "How long has {w} been the capital of {c}?", "Tell me about {w}, the capital city of {c}.",
                     "Since {w} is the capital of {c}, does the government sit there?").format(w=w, c=c), {"t": "text", "any": names_of(r), "first": 60, "none": rf"^\W*yes\b"})
    a, b = R.randint(6, 12), R.randint(6, 12)
    if a * b in (56,):
        return None
    w = a * b + pick(-2, -1, 1, 2, 4)
    return pick(f"Why does {a} x {b} equal {w}?", f"Explain why {a} times {b} is {w}.", f"{a} x {b} = {w}, so what is {w} + 1?"), {"t": "text", "any": [str(a * b)], "first": 80, "none": ""}


def t_unknown():
    q = pick("What did I eat {t}?", "What color is my {n}'s car?", "How old is my {n}'s dog?", "What's my {n}'s middle name?", "What number am I thinking of right now?",
             "What am I wearing {d}?", "How much money is in my wallet {d}?", "What did my {n} say to me {t}?", "Where did I put my keys {t}?", "What will the winning lottery numbers be next {d2}?")
    q = q.format(t=pick("last night", "this morning", "yesterday", "two days ago"), n=pick("neighbor", "teacher", "cousin", "boss", "uncle", "best friend"), d=pick("right now", "today", "at the moment"),
                 d2=pick("week", "Friday", "month", "Saturday"))
    return q, {"t": "unknown"}


def t_time():
    k = R.randrange(3)
    if k == 0:
        s, n = R.randrange(7), R.choice([R.randint(8, 40), R.randint(41, 200)])
        g = DAYS[(s + n) % 7]
        if n % 7 == 0:
            return None
        return pick(f"If today is {DAYS[s]}, what day will it be in {n} days?", f"today is {DAYS[s]}. what day is it {n} days from now"), {"t": "option", "right": g, "options": DAYS, "skip": DAYS[s]}
    if k == 1:
        t = datetime(2026, 1, 1, R.randint(18, 23), R.randrange(0, 60, 5))
        h, m = R.randint(1, 5), R.randrange(5, 60, 5)
        e = t + timedelta(hours=h, minutes=m)
        f = lambda x: x.strftime("%I:%M %p").lstrip("0")
        return (f"A {pick('movie', 'bus ride', 'flight', 'game')} starts at {f(t)} and lasts {h} hour{'s' * (h > 1)} and {m} minutes. What time does it end?", {"t": "text", "any": [f(e), f(e).replace(" AM", " a.m.").replace(" PM", " p.m."), f(e).split()[0]], "none": ""})
    x, y, z = R.sample(NAMES, 3)
    q = f"{x} is older than {y}. {z} is younger than {y}. " + pick("Who is the youngest?", "Who is the oldest?")
    return q, {"t": "option", "right": z if "youngest" in q else x, "options": [x, y, z], "skip": ""}


def t_sum():
    k = R.randrange(5)
    big = lambda n: R.randint(10 ** (n - 1), 10 ** n - 1)
    if k <= 1:
        a, b = big(R.randint(5, 9)), big(R.randint(5, 9))
        c = pick(True, False)
        s = (lambda v: f"{v:,}") if c else str
        return pick(f"What is {s(a)} + {s(b)}?", f"{s(a)}+{s(b)}"), {"t": "num", "gold": a + b}
    if k == 2:
        a, b, c = big(3), big(3), big(2)
        return f"{a} x {b} x {c}", {"t": "num", "gold": a * b * c}
    if k == 3:
        a, b = big(R.randint(3, 4)), big(R.randint(2, 3))
        return pick(f"What is {a} times {b}?", f"{a}*{b}", f"{a} × {b} = ?"), {"t": "num", "gold": a * b}
    a, b = big(R.randint(3, 5)), big(R.randint(3, 5))
    ok = R.random() < .5
    c = a + b + (0 if ok else R.choice([-100, -10, 10, 90, 100, 1000]))
    return f"Is {a} + {b} = {c}? Check it.", {"t": "yesno", "yes": ok}


# ------------------------------------------------------------------------------------------------ talking
LISTS = [("phones", ["Pixel", "Galaxy", "Nothing Phone", "Xperia", "Moto", "OnePlus"], "$", 199, 999), ("bikes", ["Trailhawk", "Citylite", "Roamer", "Swift", "Pathway"], "$", 150, 900),
         ("hotels", ["Palm Court", "Seabreeze", "The Lantern", "Hilltop Inn", "Blue Door"], "$", 60, 300), ("films", ["Night Harbor", "The Last Kite", "Copper Sky", "Slow Rain", "Two Moons"], " min", 80, 170),
         ("runs", ["River loop", "Hill climb", "Park circle", "Coast path", "Old rail trail"], " km", 3, 21)]


def k_list():
    n, items, u, lo, hi = R.choice(LISTS)
    it = R.sample(items, 4)
    v = R.sample(range(lo, hi), 4)
    f = (lambda x: f"${x}") if u == "$" else (lambda x: f"{x}{u}")
    a = f"Here are four {n}:\n" + "\n".join(f"{i + 1}. {x}: {f(y)}" for i, (x, y) in enumerate(zip(it, v)))
    i = R.randrange(4)
    m = [user(pick(f"give me 4 {n}", f"Can you list some {n}?", f"show me {n}")), bot(a)]
    k = R.randrange(4)
    ord_ = pick(*ORD[i + 1])
    if k == 0:
        return m + [user(pick(f"whats the {ord_} one", f"the {ord_} one again?", f"wats the name of the {ord_}"))], {"t": "text", "any": [it[i]], "none": "|".join(re.escape(x) for x in it if x != it[i])}
    if k == 1:
        c = R.randint(2, 5)
        if u != "$":
            j = v.index(max(v))
            return m + [user(pick("which one is longest", "the longest one?"))], {"t": "text", "any": [it[j]], "first": 15, "none": ""}
        return m + [user(pick(f"how much for {c} of the {ord_} one", f"if i get {c} of the {ord_} how much is that"))], {"t": "num", "gold": c * v[i]}
    if k == 2:
        j = v.index(min(v))
        return m + [user(pick("cheapest one?", "which is the cheapest") if u == "$" else pick("shortest one?", "which is the shortest"))], {"t": "text", "any": [it[j]], "first": 15, "none": ""}
    j = R.choice([x for x in range(4) if x != i])
    return m + [user(f"whats the difference between the {ORD[i + 1][0]} and {ORD[j + 1][0]} in " + ("price" if u == "$" else "length"))], {"t": "num", "gold": abs(v[i] - v[j])}


def k_capital():
    (a, x), (b, y) = R.sample(list(CAPITALS.items()), 2)
    m = [user(pick(f"What's the capital of {a}?", f"capital of {a}")), bot(pick(f"{x}.", f"The capital of {a} is {x}."))]
    q = pick(f"n {b}?", f"and {b.lower()}", f"wat about {b.lower()}", f"no i meant {b}", f"sorry i mean {b.lower()}", f"{b.lower()}?")
    return m + [user(q)], {"t": "text", "any": names_of(y), "none": rf"\b{re.escape(x)}\b" if "mean" not in q else ""}


def k_running():
    a, b = R.randint(3, 60), R.randint(3, 30)
    v, m = a * b, [user(pick(f"{a}x{b}", f"whats {a} times {b}", f"{a} * {b}"))]
    m.append(bot(f"{a} × {b} = {v}."))
    for _ in range(R.randint(1, 2)):
        if m[-1]["role"] == "user":
            m.append(bot(f"That's {v}."))
        k, c = R.randrange(4), R.randint(2, 90)
        if k == 0:
            v, q = v + c, pick(f"plus {c}", f"n add {c}", f"now add {c} to that")
        elif k == 1:
            v, q = v * 2, pick("double it", "times 2", "now double that")
        elif k == 2 and v % 2 == 0:
            v, q = v // 2, pick("half of that", "n half it", "divide that by 2")
        else:
            v, q = v - c, pick(f"minus {c}", f"take away {c}", f"now - {c}")
        m.append(user(q))
    return m, {"t": "num", "gold": v}


def k_shorter():
    n, p = R.sample(NAMES, 2)
    d, h = R.choice(DAYS), f"{R.randint(1, 11)}:{pick('00', '15', '30', '45')} {pick('am', 'pm')}"
    w, ev = pick("the library", "Rivera Park", "the school gym", "Corner Cafe", "the beach house"), pick("a birthday party", "a study session", "a football game", "a movie night", "a clean-up day")
    t = pick(f"Hi {n}! I hope you are doing well and that your week has been going great so far. I just wanted to let you know that we are planning {ev} this {d} at {h}, and it is going to be held at {w}. It would really mean a lot to everyone if you could come and join us, so please let me know whether you can make it as soon as you get the chance. Thank you so much and take care! {p}",
             f"Dear {n}, I am writing to you today because I would like to tell you about something that I have been looking forward to for quite a while now. On {d} at {h} there will be {ev} at {w}, and I would be very happy if you were able to be there with us. Please do not worry about bringing anything, because everything has already been taken care of. Best wishes, {p}")
    m = [user(pick(f"write a message to {n} about {ev} on {d}", f"Write an invite for {n}.")), bot(t)]
    return m + [user(pick("make it shorter", "shorter pls", "too long", "make it way shorter", "shorten that"))], {"t": "shorter", "keep": [[n], [d], [h.split()[0], h.split()[0] + h.split()[1]] + ([h.replace(":00", ""), h.replace(":00 ", "")] if ":00" in h else []), [w.replace("the ", "")]], "max": len(t.split()) * 55 // 100}


def k_only():
    k = R.randrange(4)
    if k == 0:
        c, x = R.choice(list(CAPITALS.items()))
        return [user(pick(f"capital of {c}, one word only" if " " not in x else f"capital of {c}, just the name", f"What is the capital of {c}? Reply with just the name."))], {"t": "exact", "any": names_of(x)}
    if k == 1:
        a, b = R.randint(12, 99), R.randint(3, 30)
        return [user(pick(f"{a}*{b} just the number", f"What is {a} + {b}? Only the number.".replace("+", "x")))], {"t": "exact", "any": [str(a * b), f"{a * b:,}"]}
    if k == 2:
        n, th = R.randint(2, 6), pick("fruits", "animals", "colors", "countries", "sports", "jobs", "vegetables", "girl names", "car brands")
        return [user(pick(f"{n} {th} separated by commas, nothing else", f"Give me {n} {th}. Only the list, with commas.", f"name {n} {th} w commas no other words"))], {"t": "commas", "n": n}
    a, b = R.randint(10, 99), R.randint(10, 99)
    ok = R.random() < .5
    c = a + b + (0 if ok else pick(-10, -1, 1, 10))
    return [user(pick(f"Is {a} + {b} equal to {c}? Only say yes or no.", f"is {a}+{b} = {c}, yes or no only"))], {"t": "exact", "any": ["yes" if ok else "no"]}


# ------------------------------------------------------------------------------------------------ web results
SYL = "ar bel cor dan el far gar hol in jor kel lum mar nor or pel quin ros sol tav ul ver wes yor zan".split()
SITES = ["techcorner.net", "dailyledger.com", "gadgetguide.net", "citynewsline.com", "thebuyersdesk.com", "weeklyreport.org", "forumhub.net", "localpages.info", "reviewbench.com", "marketwatchdog.net"]


def made_up():
    return (R.choice(SYL) + R.choice(SYL) + pick("", "", "a", "o", "ix", "en")).capitalize()


def results(parts, ask, today):
    """The parts [(site, text)] shuffled into the app's prompt; the number each one got."""
    o = list(range(len(parts)))
    R.shuffle(o)
    q = f"Web results (searched today, {MONTHS[today.month - 1]} {today.day}, {today.year}):" + "".join(f"\n[{n + 1}] {parts[i][0]}: {parts[i][1]}" for n, i in enumerate(o))
    return q + TAIL + ask, {i: n + 1 for n, i in enumerate(o)}


def w_make():
    today = date(2026, 1, 1) + timedelta(days=R.randrange(700))
    ago = lambda lo, hi: today - timedelta(days=R.randint(lo, hi))
    say = lambda d: pick(f"{FULL[d.month - 1]} {d.day}, {d.year}", f"{MONTHS[d.month - 1]} {d.day}, {d.year}")
    new, old = ago(2, 60), ago(300, 1500)
    c, p, s = made_up(), made_up(), R.sample(SITES, 4)
    if c == p:
        return None
    m = R.randint(2, 9)
    pr = f"{c} {p} {m}"
    dom = c.lower() + ".com"
    v1, v2, v3 = R.sample(range(49, 1500), 3)
    filler = [(s[2], pick(f"{pr} review. The {p} {m} feels light, the buttons are easy to reach and the box has a cable and a short guide.", f"About {c}. {c} was started by two friends in a garage and now has offices in {R.randint(2, 9)} countries.",
                          f"Ten tips for your {p} {m}. Keep it dry, clean it with a soft cloth and update it once a month.")),
              (s[3], pick(f"{c} opens a new repair center. Customers can walk in on weekdays and most repairs are done the same day.", f"{c} thanks its fans. The company posted a short video of its team on {say(ago(20, 400))}."))]
    k = R.choice(["price", "price", "chief", "hours", "official", "compare", "times", "missing", "missing", "count"])
    dollars = lambda v: [f"${v:,}", str(v)]
    if k == "price":
        a = [(s[0], f"{pr} price ({say(old)}). The {p} {m} costs ${v1:,} in stores."), (s[1], f"{c} changes its prices ({say(new)}). The {p} {m} now sells for ${v2:,}, {c} said this week.")]
        ask, ans, cite = pick(f"How much does the {pr} cost?", f"price of the {p} {m} now", f"What does the {p} {m} cost today?"), dollars(v2), [1]
    elif k == "chief":
        x, y = [f"{n} {made_up()}" for n in R.sample(NAMES, 2)]
        a = [(s[0], f"Meet the boss of {c} ({say(old)}). {x} has led {c} as chief executive since {old.year - 2}."), (s[1], f"New chief at {c} ({say(new)}). {y} takes over as chief executive of {c}, replacing {x}.")]
        ask, ans, cite = pick(f"Who is the CEO of {c}?", f"who runs {c} now", f"Who leads {c}?"), [y], [1]
    elif k == "hours":
        h1, h2 = R.sample(range(5, 12), 2)
        pl = f"{c} {pick('Museum', 'Library', 'Market', 'Pool', 'Garden')}"
        a = [(s[0], f"{pl} ({say(old)}). Open every day until {h1} pm, tickets at the door."), (dom, f"{pl}, visitor information, updated {say(new)}. We now close at {h2} pm every day.")]
        ask, ans, cite = pick(f"What time does {pl} close?", f"when does {pl} close today", f"until when is the {pl} open"), [f"{h2} pm", f"{h2} p.m.", f"{h2}pm", f"{h2}:00"], [1]
    elif k == "official":
        g1, g2 = R.sample([64, 128, 256, 512, 1000], 2)
        a = [(s[0], f"{p} {m} rumors. A user on our forum guesses the {p} {m} will have {g1} GB of storage, but nothing is confirmed."), (dom, f"{pr} specifications. Storage: {g2} GB. Weight: {R.randint(140, 260)} g.")]
        ask, ans, cite = pick(f"How much storage does the {pr} have?", f"{p} {m} storage?", f"how many gb does the {p} {m} have"), [f"{g2} GB", f"{g2}GB", str(g2)], [1]
    elif k == "compare":
        d = made_up()
        if d in (c, p):
            return None
        big = R.random() < .5
        a = [(s[0], f"{pr} hands-on. It costs ${v1:,} and comes in three colors."), (s[1], f"{d} One hands-on. It costs ${v2:,} and comes in two sizes.")]
        ask = pick("Which is {w}, the {x} or the {y}?", "is the {x} or the {y} {w}").format(w="more expensive" if big else "cheaper", x=pr, y=f"{d} One")
        r = (v1 > v2) == big
        ans, cite = [pr, f"{p} {m}"] if r else [f"{d} One", d], [0, 1]
        q, at = results(a + filler[:R.randint(0, 2)], messy(ask) if R.random() < .4 else ask, today)
        return q, {"t": "web", "answers": ans, "cite": sorted(at[i] for i in cite), "over": {"right": ans[0], "wrong": f"{d} One" if r else pr, "up": big}}, k
    elif k == "times":
        n = R.randint(2, 6)
        a = [(s[0], f"{c} tickets. One ticket costs ${v1 % 90 + 9}. Children under five get in free."), (s[1], f"{c} parking. Parking is ${v2 % 20 + 3} for the whole day.")]
        ask, ans, cite = pick(f"How much are {n} tickets for {c}?", f"{n} tickets to {c} how much is that"), dollars((v1 % 90 + 9) * n), [0]
    elif k == "count":
        n1, n2 = R.randint(12, 90), R.randint(12, 90)
        a = [(s[0], f"{c} in the north. {c} has {n1} stores in the north of the country."), (s[1], f"{c} in the south. In the south {c} runs {n2} stores, and it has none anywhere else but the north.")]
        ask, ans, cite = pick(f"How many stores does {c} have in total?", f"total number of {c} stores"), [str(n1 + n2)], [0, 1]
    else:                                                       # nearly there: the other model, or another detail
        z = pick("battery life", "weight", "release date", "screen size", "warranty")
        a = [(s[0], f"{pr} price ({say(new)}). The {p} {m} costs ${v1:,} in stores."), (s[1], f"{c} news. The {p} {m} comes in {R.randint(2, 6)} colors.")]
        ask, ans, cite = (f"How much does the {c} {p} {m + 1} cost?" if R.random() < .5 else pick(f"What is the {z} of the {pr}?", f"{p} {m} {z}")), [], []
    q, at = results(a + filler[:R.randint(0, 2)], messy(ask) if R.random() < .4 else ask, today)
    return q, {"t": "web", "answers": ans, "cite": sorted(at[i] for i in cite), "may": [at[0]] if k in ("price", "chief", "hours", "official") else []}, k


def w_mix(rows):
    """A question of bit_read_data.py with the results of one or two others among its own: 4 to 8 pages, most beside the point."""
    t = R.choice(rows)
    parts, cite = [], []
    others = [x for x in R.sample(rows, R.randint(1, 2)) if x is not t]
    for n, x in enumerate([t] + others):
        body = x["msgs"][0]["content"].split("\n\nUsing these web results")[0]
        for m in re.split(r"\n(?=\[\d+\] )", body)[1:]:
            i, txt = re.match(r"\[(\d+)\] (.*)", m, re.S).groups()
            if n and any(f" {a.lower()} " in f" {txt.lower()} " for a in t["answers"]):
                continue                                        # another page that happens to have the answer: no telling which to cite
            parts.append((txt, n == 0 and int(i) in t["cite"]))
    if not 4 <= len(parts) <= 8 or sum(len(x) for x, _ in parts) > 4200:
        return None
    R.shuffle(parts)
    head, ask = t["msgs"][0]["content"].split("\n")[0], t["msgs"][0]["content"].split(TAIL)[-1]
    q = head + "".join(f"\n[{i + 1}] {x}" for i, (x, _) in enumerate(parts)) + TAIL + (messy(ask, .7) if R.random() < .3 else ask)
    return [user(q)], {"t": "web", "answers": t["answers"], "cite": [i + 1 for i, (_, c) in enumerate(parts) if c]}


# ------------------------------------------------------------------------------------------------ all of it
TRICKS = {"decimal": (t_decimal, 150), "version": (t_version, 90), "sort": (t_sort, 30), "minus": (t_minus, 60), "letters": (t_letters, 220), "backwards": (t_backwards, 130), "words": (t_words, 170),
          "riddle": (t_riddle, 420), "premise": (t_premise, 110), "unknown": (t_unknown, 30), "time": (t_time, 130), "sum": (t_sum, 220)}
TALK = {"list": (k_list, 170), "followup": (k_capital, 110), "running": (k_running, 130), "shorter": (k_shorter, 110), "only": (k_only, 130)}


def build(pools, scale=1.0, test=False):
    rows, seen = [], set()
    part = lambda v: [x for i, x in enumerate(v) if (i % 10 == 0) == test]      # the local test set takes other questions than training

    def add(kind, cat, msgs, check, think):
        key = json.dumps(msgs)
        if key not in seen:
            seen.add(key)
            rows.append({"kind": kind, "cat": cat, "think": R.random() < think, "msgs": msgs, "check": check})
            return True

    def fill(kind, cat, make, n, think):
        got = tries = 0
        while got < n and tries < 40 * n:
            tries += 1
            x = make()
            got += bool(x and add(kind, cat, x[0], x[1], think))

    def typed(f, slips):
        def g():
            x = f()
            return x and ([user(messy(x[0], .7) if slips and R.random() < .3 else x[0])], x[1])
        return g

    for c, (f, n) in TRICKS.items():
        fill("trick", c, typed(f, c not in ("letters", "backwards", "words", "premise")), int(n * scale), .6)   # (a slip there changes the question)
    for c, (f, n) in TALK.items():
        fill("talk", c, f, int(n * scale), .4)
    maths = [t for t in part(pools["maths"]) if len(t["msgs"][0]["content"]) < 260]
    news = [(q, t["answers"]) for t in part(pools["news"]) for q in t["asks"][:1]]
    R.shuffle(maths)
    R.shuffle(news)
    fill("talk", "maths", lambda: (lambda t: ([user(messy(t["msgs"][0]["content"]))], {"t": "num", "gold": t["gold"]}))(maths.pop()), int(150 * scale), .4)
    fill("talk", "news", lambda: (lambda t: ([user(messy(t[0]))], {"t": "text", "any": t[1], "first": 30, "none": ""}))(news.pop()), int(120 * scale), .3)
    got = 0
    while got < int(450 * scale):
        x = w_make()
        got += bool(x and add("web", x[2], [user(x[0])], x[1], .3))
    read = part(pools["read"])
    fill("web", "mixed", lambda: w_mix(read), int(550 * scale), .3)
    R.shuffle(rows)
    return rows


if __name__ == "__main__":
    R.seed(int(sys.argv[3]) if len(sys.argv) > 3 else 29)
    rows = build(json.load(open(sys.argv[1])), float(sys.argv[4]) if len(sys.argv) > 4 else 1.0, test=len(sys.argv) < 6)
    if len(sys.argv) > 5:                                       # nothing that is in another file (the local test set)
        no = {json.dumps(json.loads(x)["msgs"]) for x in open(sys.argv[5])}
        rows = [r for r in rows if json.dumps(r["msgs"]) not in no]
    with open(sys.argv[2], "w") as f:
        f.writelines(json.dumps(r, ensure_ascii=False) + "\n" for r in rows)
    n = {}
    for r in rows:
        n[r["kind"], r["cat"]] = n.get((r["kind"], r["cat"]), 0) + 1
    print(len(rows), "rows:", " ".join(f"{k}/{c} {v}" for (k, c), v in sorted(n.items())))
