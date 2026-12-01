#!/usr/bin/env python3
"""
Bit: tiny AIs that answer simple questions, in two sizes with exact parameter counts.

    100k   4 layers, 48 wide, 130-character context: exactly 100,000 parameters
    1m     8 layers, 96 wide, 291-character context: exactly 1,000,000 parameters,
           trained on a bigger set (spelling, number words, roman numerals, past tenses,
           continents, more capitals, animal kinds and food, money, planets)

Character-level transformers (GPT-style) trained from scratch on generated questions. They
read your question one character at a time and write the answer one character at a time.

Python 3.9+, PyTorch, NumPy.

    python3 tiny_qa.py train --size 1m   build the dataset, train, test, export web/brain-1m.bin
    python3 tiny_qa.py chat  --size 1m   ask it questions in the terminal
    python3 tiny_qa.py count --size 1m   list all 1,000,000 parameters
    python3 tiny_qa.py gguf  --size 1m   write bit-1m.gguf for llama.cpp / the Offline AI app

--size defaults to 100k.
"""

import argparse
import json
import math
import os
import random
import re
import time

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

HERE = os.path.dirname(os.path.abspath(__file__))

# ---------------------------------------------------------------------------
# Vocabulary and text clean-up (web/bit.js does exactly the same)
# ---------------------------------------------------------------------------

CHARS = "\n |abcdefghijklmnopqrstuvwxyz0123456789'.,!?+-*="
assert len(CHARS) == 48
STOI = {c: i for i, c in enumerate(CHARS)}
SEP, END = "|", "\n"
V = len(CHARS)

# Every size-dependent setting. use_size() copies one into the module globals below, which the
# classes and functions read when they run.
SIZES = {
    "100k": dict(params=100_000, D=48, L=4, H=136, HEADS=4, CTX=130, MAX_Q=64, MAX_A=64, untied=False,
                 extended=False, steps=9_000, batch=192, lr=3e-3, eval_limit=None,
                 ckpt="bit.pt", web="brain.bin", gguf="bit-100k.gguf", tests="test_questions.json",
                 name="Bit 100K", says="100,000"),
    "1m": dict(params=1_000_000, D=96, L=8, H=428, HEADS=3, CTX=291, MAX_Q=128, MAX_A=160, untied=True,
               extended=True, steps=5_000, batch=160, lr=1.5e-3, eval_limit=300,
               ckpt="bit-1m.pt", web="brain-1m.bin", gguf="bit-1m.gguf", tests="test_questions-1m.json",
               name="Bit 1M", says="1,000,000"),
}


def use_size(name):
    global SIZE, CTX, MAX_Q, MAX_A, D, L, H, HEADS, UNTIED
    SIZE = dict(SIZES[name], size=name)
    CTX, MAX_Q, MAX_A = SIZE["CTX"], SIZE["MAX_Q"], SIZE["MAX_A"]   # context, longest question, answer
    D, L, H, HEADS, UNTIED = SIZE["D"], SIZE["L"], SIZE["H"], SIZE["HEADS"], SIZE["untied"]
    assert MAX_Q + 1 + MAX_A + 1 <= CTX


use_size("100k")


def clean(q):
    q = q.lower().replace("’", "'").replace("×", "*")
    q = "".join(c if c in STOI and c not in "|\n" else " " for c in q)
    q = re.sub(r"(\d)\s*([+\-*x=])\s*(?=\d)", r"\1 \2 ", q)
    q = " ".join(q.split())
    q = re.sub(r"[\s?.!=]+$", "", q)
    return q[:MAX_Q]


def encode(s):
    return [STOI[c] for c in s]


# ---------------------------------------------------------------------------
# The dataset: every question is generated, nothing downloaded
# ---------------------------------------------------------------------------

def article_variants(phrase):
    """'a banana' -> ['a banana', 'banana'] so it copes with people dropping articles."""
    for art in ("the ", "a ", "an "):
        if phrase.startswith(art):
            return [phrase, phrase[len(art):]]
    return [phrase]


def build_dataset(seed=0, extended=False):
    rng = random.Random(seed)
    data = {}          # category -> list of (question, answer, group)

    def add(cat, q, a, group):
        data.setdefault(cat, []).append((clean(q), a, group))

    # Arithmetic. Whole (a, b) pairs are held out for testing, so passing the test means it
    # worked the sum out from what it learned, not that it saw that exact sum before.
    add_t = ["what is {a} plus {b}", "what's {a} + {b}", "{a} + {b}", "{a} plus {b}",
             "add {a} and {b}", "what is {a} + {b}", "{a}+{b}="]
    sub_t = ["what is {a} minus {b}", "what's {a} - {b}", "{a} - {b}", "{a} minus {b}",
             "subtract {b} from {a}"]
    mul_t = ["what is {a} times {b}", "what's {a} * {b}", "{a} x {b}", "{a} times {b}",
             "multiply {a} by {b}", "what is {a} x {b}"]
    amax = 31 if extended else 21
    for a in range(amax):
        for b in range(amax):
            for t in add_t:
                add("addition", t.format(a=a, b=b), str(a + b), f"add{a},{b}")
            if b <= a:
                for t in sub_t:
                    add("subtraction", t.format(a=a, b=b), str(a - b), f"sub{a},{b}")
            if a <= 12 and b <= 12:
                for t in mul_t:
                    add("multiplication", t.format(a=a, b=b), str(a * b), f"mul{a},{b}")

    pairs = [(a, b) for a in range(51) for b in range(51) if a != b]
    if extended:
        big = [(a, b) for a in range(101) for b in range(101) if a != b and max(a, b) > 50]
        pairs += rng.sample(big, 2500)
    for a, b in pairs:
            g = f"cmp{a},{b}"
            add("comparing", f"which is bigger {a} or {b}", str(max(a, b)), g)
            add("comparing", f"which is smaller {a} or {b}", str(min(a, b)), g)
            add("comparing", f"which is more {a} or {b}", str(max(a, b)), g)
            add("comparing", f"is {a} bigger than {b}", "yes" if a > b else "no", g)
            add("comparing", f"is {a} less than {b}", "yes" if a < b else "no", g)

    nmax = 201 if extended else 101
    for n in range(nmax):
        g = f"num{n}"
        for t in ("is {n} even", "is {n} an even number"):
            add("even and odd", t.format(n=n), "yes" if n % 2 == 0 else "no", g)
        for t in ("is {n} odd", "is {n} an odd number"):
            add("even and odd", t.format(n=n), "yes" if n % 2 else "no", g)
        if n < nmax - 1:
            for t in ("what comes after {n}", "what number comes after {n}", "{n} plus one"):
                add("counting", t.format(n=n), str(n + 1), g)
        if n > 0:
            for t in ("what comes before {n}", "what number comes before {n}"):
                add("counting", t.format(n=n), str(n - 1), g)

    # Sequences: days, months, letters, seasons.
    days = "monday tuesday wednesday thursday friday saturday sunday".split()
    months = ("january february march april may june july august september october "
              "november december").split()
    for seq, word in ((days, "day"), (months, "month")):
        for i, x in enumerate(seq):
            nxt, prv = seq[(i + 1) % len(seq)], seq[i - 1]
            for t in ("what comes after {x}", "what {w} comes after {x}", "what is the {w} after {x}"):
                add("days and months", t.format(x=x, w=word), nxt, f"after {x}")
            for t in ("what comes before {x}", "what {w} comes before {x}", "what is the {w} before {x}"):
                add("days and months", t.format(x=x, w=word), prv, f"before {x}")
    for q, a in [("what is the first day of the week", "monday"), ("what is the first month", "january"),
                 ("what is the last month", "december"), ("what is the first month of the year", "january"),
                 ("what is the last month of the year", "december"), ("what days are the weekend", "saturday and sunday")]:
        add("days and months", q, a, q)
    letters = "abcdefghijklmnopqrstuvwxyz"
    for i, c in enumerate(letters):
        if i < 25:
            for t in ("what letter comes after {c}", "what comes after the letter {c}"):
                add("letters", t.format(c=c), letters[i + 1], f"after {c}")
        if i > 0:
            for t in ("what letter comes before {c}", "what comes before the letter {c}"):
                add("letters", t.format(c=c), letters[i - 1], f"before {c}")
    for q, a in [("what is the first letter of the alphabet", "a"), ("what is the last letter of the alphabet", "z")]:
        add("letters", q, a, q)
    seasons = ["spring", "summer", "fall", "winter"]
    for i, s in enumerate(seasons):
        for t in ("what season comes after {s}", "what comes after {s}"):
            add("days and months", t.format(s=s), seasons[(i + 1) % 4], f"season {s}")
    add("days and months", "what season comes after autumn", "winter", "season fall")

    # Facts with several phrasings each. Some phrasings are held out to test paraphrasing.
    def facts(cat, templates, table):
        for subject, answer in table:
            for t in templates:
                for s in article_variants(subject) if "{x}" in t else [subject]:
                    add(cat, t.format(x=s), answer, f"{cat}:{subject}")

    facts("capitals", ["what is the capital of {x}", "what's the capital of {x}", "capital of {x}",
                       "{x} capital", "what city is the capital of {x}", "tell me the capital of {x}"], [
        ("france", "paris"), ("germany", "berlin"), ("italy", "rome"), ("spain", "madrid"),
        ("england", "london"), ("the uk", "london"), ("japan", "tokyo"), ("china", "beijing"),
        ("russia", "moscow"), ("canada", "ottawa"), ("the usa", "washington dc"),
        ("america", "washington dc"), ("the united states", "washington dc"), ("mexico", "mexico city"),
        ("brazil", "brasilia"), ("argentina", "buenos aires"), ("egypt", "cairo"), ("india", "new delhi"),
        ("australia", "canberra"), ("south korea", "seoul"), ("north korea", "pyongyang"),
        ("ireland", "dublin"), ("portugal", "lisbon"), ("greece", "athens"), ("turkey", "ankara"),
        ("sweden", "stockholm"), ("norway", "oslo"), ("denmark", "copenhagen"), ("finland", "helsinki"),
        ("poland", "warsaw"), ("the netherlands", "amsterdam"), ("belgium", "brussels"),
        ("austria", "vienna"), ("switzerland", "bern"), ("ukraine", "kyiv"), ("kenya", "nairobi"),
        ("nigeria", "abuja"), ("thailand", "bangkok"), ("vietnam", "hanoi"), ("the philippines", "manila"),
        ("indonesia", "jakarta"), ("peru", "lima"), ("chile", "santiago"), ("colombia", "bogota"),
        ("cuba", "havana"), ("iran", "tehran"), ("iraq", "baghdad"), ("saudi arabia", "riyadh"),
        ("pakistan", "islamabad"), ("new zealand", "wellington"), ("scotland", "edinburgh"),
        ("wales", "cardiff"), ("hungary", "budapest"), ("the czech republic", "prague"),
        ("jamaica", "kingston"), ("morocco", "rabat"), ("ghana", "accra"), ("ethiopia", "addis ababa"),
    ])
    facts("colours", ["what color is {x}", "what colour is {x}", "{x} is what color",
                      "what is the color of {x}", "tell me the color of {x}"], [
        ("the sky", "blue"), ("grass", "green"), ("a banana", "yellow"), ("snow", "white"),
        ("coal", "black"), ("blood", "red"), ("an orange", "orange"), ("a strawberry", "red"),
        ("a lemon", "yellow"), ("the sun", "yellow"), ("a carrot", "orange"), ("milk", "white"),
        ("chocolate", "brown"), ("a tomato", "red"), ("a cucumber", "green"), ("a frog", "green"),
        ("an elephant", "gray"), ("a crow", "black"), ("a pig", "pink"), ("the ocean", "blue"),
        ("a lime", "green"), ("a cherry", "red"), ("a pumpkin", "orange"), ("a polar bear", "white"),
        ("a zebra", "black and white"), ("a panda", "black and white"), ("dirt", "brown"),
        ("a fire truck", "red"), ("a school bus", "yellow"), ("an apple", "red or green"),
        ("a flamingo", "pink"), ("a leaf", "green"), ("the moon", "gray"), ("a cloud", "white"),
        ("a broccoli", "green"), ("a grape", "purple or green"), ("an eggplant", "purple"),
    ])
    for a, b, mix in [("blue", "yellow", "green"), ("red", "white", "pink"), ("red", "yellow", "orange"),
                      ("red", "blue", "purple"), ("black", "white", "gray")]:
        for x, y in ((a, b), (b, a)):
            for t in ("what do you get when you mix {x} and {y}", "what color is {x} and {y} mixed",
                      "{x} and {y} make what color", "mix {x} and {y}"):
                add("colours", t.format(x=x, y=y), mix, f"mix {a} {b}")
    facts("animal sounds", ["what does {x} say", "what sound does {x} make", "what noise does {x} make",
                            "what does the {x} say"], [
        ("a cow", "moo"), ("a dog", "woof"), ("a cat", "meow"), ("a duck", "quack"), ("a sheep", "baa"),
        ("a pig", "oink"), ("a horse", "neigh"), ("a lion", "roar"), ("a snake", "hiss"),
        ("an owl", "hoot"), ("a rooster", "cock a doodle doo"), ("a chicken", "cluck"),
        ("a frog", "ribbit"), ("a bee", "buzz"), ("a mouse", "squeak"), ("a wolf", "howl"),
        ("a donkey", "hee haw"), ("a goat", "baa"), ("a bird", "tweet"), ("a crow", "caw"),
    ])
    for q in list(data["animal sounds"]):
        if "the a " in q[0] or "the an " in q[0]:
            data["animal sounds"].remove(q)
    facts("legs and counts", ["how many legs does {x} have", "how many legs has {x}",
                              "number of legs on {x}"], [
        ("a spider", "8"), ("a dog", "4"), ("a cat", "4"), ("a bird", "2"), ("a person", "2"),
        ("an ant", "6"), ("an insect", "6"), ("a fish", "0"), ("a snake", "0"), ("a horse", "4"),
        ("a cow", "4"), ("a chicken", "2"), ("a duck", "2"), ("a frog", "4"), ("a kangaroo", "2"),
        ("a bee", "6"), ("an octopus", "8"), ("a crab", "10"), ("a human", "2"), ("a table", "4"),
        ("a chair", "4"), ("a stool", "3"), ("an elephant", "4"), ("a penguin", "2"),
    ])
    facts("legs and counts", ["how many {x}", "how many {x} are there", "tell me how many {x}"], [
        ("days in a week", "7"), ("days are in a week", "7"), ("months in a year", "12"),
        ("hours in a day", "24"), ("minutes in an hour", "60"), ("seconds in a minute", "60"),
        ("days in a year", "365"), ("weeks in a year", "52"), ("letters in the alphabet", "26"),
        ("sides does a triangle have", "3"), ("sides does a square have", "4"),
        ("sides does a pentagon have", "5"), ("sides does a hexagon have", "6"),
        ("sides does an octagon have", "8"), ("wheels on a bike", "2"), ("wheels on a car", "4"),
        ("wheels on a tricycle", "3"), ("fingers on one hand", "5"), ("fingers do you have", "10"),
        ("toes do you have", "10"), ("eyes do people have", "2"), ("planets in the solar system", "8"),
        ("continents are there", "7"), ("continents", "7"), ("oceans", "5"), ("colors in a rainbow", "7"),
        ("players on a soccer team", "11"), ("days in february", "28 or 29"), ("cents in a dollar", "100"),
        ("hearts does an octopus have", "3"), ("arms does an octopus have", "8"), ("zeros in a million", "6"),
        ("zeros in a thousand", "3"), ("years in a century", "100"), ("years in a decade", "10"),
        ("strings on a guitar", "6"), ("keys on a piano", "88"), ("bones in the human body", "206"),
    ])
    for q in list(data["legs and counts"]):
        if "are there" in q[0] and any(w in q[0] for w in (" have ", " are in ", " do ", "are there are")):
            data["legs and counts"].remove(q)
    opposites = [("hot", "cold"), ("big", "small"), ("up", "down"), ("left", "right"), ("day", "night"),
                 ("fast", "slow"), ("happy", "sad"), ("tall", "short"), ("old", "young"), ("open", "closed"),
                 ("wet", "dry"), ("full", "empty"), ("hard", "soft"), ("loud", "quiet"), ("rich", "poor"),
                 ("win", "lose"), ("yes", "no"), ("in", "out"), ("on", "off"), ("good", "bad"),
                 ("black", "white"), ("love", "hate"), ("early", "late"), ("push", "pull"), ("top", "bottom"),
                 ("front", "back"), ("high", "low"), ("strong", "weak"), ("thick", "thin"), ("clean", "dirty"),
                 ("near", "far"), ("true", "false"), ("buy", "sell"), ("give", "take"), ("always", "never"),
                 ("more", "less"), ("first", "last"), ("inside", "outside"), ("sweet", "sour"),
                 ("asleep", "awake"), ("laugh", "cry"), ("boy", "girl"), ("man", "woman"), ("king", "queen"),
                 ("cheap", "expensive"), ("summer", "winter"), ("north", "south"), ("east", "west"),
                 ("start", "finish"), ("friend", "enemy"), ("heavy", "light"), ("smooth", "rough"),
                 ("found", "lost"), ("before", "after"), ("question", "answer"), ("happy", "sad")]
    table = {}
    for a, b in opposites:
        table.setdefault(a, b)
        table.setdefault(b, a)
    facts("opposites", ["what is the opposite of {x}", "what's the opposite of {x}", "opposite of {x}",
                        "the opposite of {x} is", "what word means the opposite of {x}"], list(table.items()))
    facts("plurals", ["what is the plural of {x}", "plural of {x}", "what's the plural of {x}",
                      "more than one {x} is called"], [
        ("mouse", "mice"), ("child", "children"), ("foot", "feet"), ("tooth", "teeth"), ("man", "men"),
        ("woman", "women"), ("goose", "geese"), ("person", "people"), ("sheep", "sheep"), ("fish", "fish"),
        ("cat", "cats"), ("dog", "dogs"), ("box", "boxes"), ("baby", "babies"), ("knife", "knives"),
        ("leaf", "leaves"), ("wolf", "wolves"), ("cactus", "cacti"), ("ox", "oxen"), ("bus", "buses"),
        ("city", "cities"), ("potato", "potatoes"), ("deer", "deer"), ("house", "houses"),
    ])
    facts("baby animals", ["what is a baby {x} called", "what do you call a baby {x}", "baby {x} is called",
                           "a baby {x} is a"], [
        ("dog", "puppy"), ("cat", "kitten"), ("cow", "calf"), ("sheep", "lamb"), ("horse", "foal"),
        ("duck", "duckling"), ("frog", "tadpole"), ("bear", "cub"), ("lion", "cub"), ("goat", "kid"),
        ("kangaroo", "joey"), ("swan", "cygnet"), ("deer", "fawn"), ("pig", "piglet"), ("owl", "owlet"),
    ])
    facts("languages", ["what language do they speak in {x}", "what language is spoken in {x}",
                        "what do people speak in {x}"], [
        ("france", "french"), ("spain", "spanish"), ("germany", "german"), ("japan", "japanese"),
        ("china", "chinese"), ("italy", "italian"), ("brazil", "portuguese"), ("mexico", "spanish"),
        ("russia", "russian"), ("england", "english"), ("portugal", "portuguese"), ("greece", "greek"),
        ("korea", "korean"), ("egypt", "arabic"), ("the netherlands", "dutch"), ("america", "english"),
    ])

    # One-off facts, each with a few hand-written phrasings.
    general = [
        (["what is the biggest planet", "which planet is the biggest", "what's the largest planet", "largest planet"], "jupiter"),
        (["what is the smallest planet", "which planet is the smallest"], "mercury"),
        (["which planet is closest to the sun", "what planet is closest to the sun", "closest planet to the sun"], "mercury"),
        (["what is the hottest planet", "which planet is the hottest"], "venus"),
        (["what is the red planet", "which planet is red", "which planet is called the red planet"], "mars"),
        (["what planet do we live on", "where do we live", "what planet are we on"], "earth"),
        (["which planet has rings", "what planet has big rings"], "saturn"),
        (["what is the closest star", "what is the nearest star", "what star is closest to earth"], "the sun"),
        (["is the sun a star", "is the sun a planet"], None),
        (["what do bees make", "what do bees produce"], "honey"),
        (["what do cows give us", "what do we get from cows", "what do cows make"], "milk"),
        (["what do chickens lay", "what do hens lay"], "eggs"),
        (["what is ice made of", "what is snow made of", "what is frozen water called"], None),
        (["what is the fastest land animal", "what is the fastest animal on land", "fastest land animal"], "cheetah"),
        (["what is the biggest animal", "what is the largest animal", "biggest animal in the world"], "blue whale"),
        (["what is the tallest animal", "which animal is the tallest"], "giraffe"),
        (["what is the largest ocean", "what is the biggest ocean", "biggest ocean"], "pacific"),
        (["what is the biggest country", "what is the largest country", "biggest country in the world"], "russia"),
        (["what is the longest river", "longest river in the world"], "nile"),
        (["what is the tallest mountain", "what is the highest mountain", "tallest mountain in the world"], "everest"),
        (["what do plants need to grow", "what does a plant need"], "sun and water"),
        (["what do we breathe", "what gas do we breathe in", "what do people breathe"], "air"),
        (["what gas do plants make", "what do plants breathe out"], "oxygen"),
        (["what is h2o", "what is h2o made of"], None),
        (["what shape has 3 sides", "what shape has three sides"], "triangle"),
        (["what shape has 4 equal sides", "what shape has four equal sides"], "square"),
        (["what shape has no corners", "what shape is round"], "circle"),
        (["at what temperature does water freeze", "when does water freeze", "what is the freezing point of water"], "0 degrees c"),
        (["at what temperature does water boil", "when does water boil", "what is the boiling point of water"], "100 degrees c"),
        (["where do fish live", "where does a fish live"], "in water"),
        (["where do penguins live", "where does a penguin live"], "antarctica"),
        (["where do kangaroos live", "where does a kangaroo live"], "australia"),
        (["where do polar bears live", "where does a polar bear live"], "the arctic"),
        (["what do you use to write", "what do you write with"], "a pen"),
        (["what do you use to cut paper", "what cuts paper"], "scissors"),
        (["what do you sleep on", "where do you sleep"], "a bed"),
        (["who wrote romeo and juliet", "who wrote hamlet"], "shakespeare"),
        (["who painted the mona lisa", "who made the mona lisa"], "leonardo da vinci"),
        (["who discovered gravity", "who found gravity"], "isaac newton"),
        (["who was the first person on the moon", "who walked on the moon first", "first man on the moon"], "neil armstrong"),
        (["who was the first president of the usa", "who was the first us president", "first president of america"], "george washington"),
        (["what is the biggest continent", "what is the largest continent"], "asia"),
        (["what is the smallest continent"], "australia"),
        (["what is the coldest continent"], "antarctica"),
        (["what do caterpillars turn into", "what does a caterpillar become"], "butterflies"),
        (["what do tadpoles turn into", "what does a tadpole become"], "frogs"),
        (["what do pandas eat", "what does a panda eat"], "bamboo"),
        (["what do monkeys eat", "what do monkeys like to eat"], "bananas"),
        (["what do rabbits eat", "what does a rabbit eat"], "carrots and grass"),
        (["what do cows eat", "what does a cow eat"], "grass"),
        (["what is the opposite of a question"], "an answer"),
        (["what is the sun", "what is the sun made of"], None),
        (["what is a baby human called", "what do you call a baby person"], "a baby"),
        (["what is a group of wolves called", "group of wolves"], "a pack"),
        (["what is a group of fish called", "group of fish"], "a school"),
        (["what is a group of cows called", "group of cows"], "a herd"),
        (["what is the square root of 9", "square root of 9"], "3"),
        (["what is the square root of 16", "square root of 16"], "4"),
        (["what is the square root of 25", "square root of 25"], "5"),
        (["what is the square root of 100", "square root of 100"], "10"),
        (["what is half of 10", "half of 10"], "5"),
        (["what is half of 100", "half of 100"], "50"),
        (["what is a dozen", "how many is a dozen", "how many in a dozen"], "12"),
        (["what is pi", "what is the value of pi"], "about 3.14"),
    ]
    special = {
        "is the sun a star": "yes", "is the sun a planet": "no", "what is ice made of": "water",
        "what is snow made of": "water", "what is frozen water called": "ice", "what is h2o": "water",
        "what is h2o made of": "hydrogen and oxygen", "what is the sun": "a star",
        "what is the sun made of": "hot gas",
    }
    for qs, a in general:
        for q in qs:
            add("facts", q, a if a is not None else special[q], f"fact:{qs[0]}")

    yes_no = [
        ("is fire hot", "yes"), ("is ice cold", "yes"), ("is ice hot", "no"), ("is fire cold", "no"),
        ("is the sun hot", "yes"), ("is snow cold", "yes"), ("is snow hot", "no"), ("is the sky green", "no"),
        ("is the sky blue", "yes"), ("is grass green", "yes"), ("is grass blue", "no"),
        ("can fish swim", "yes"), ("can birds fly", "yes"), ("can dogs fly", "no"), ("can pigs fly", "no"),
        ("can cats bark", "no"), ("can dogs bark", "yes"), ("can cats meow", "yes"), ("can fish fly", "no"),
        ("do fish have legs", "no"), ("is the earth flat", "no"), ("is the earth round", "yes"),
        ("is water wet", "yes"), ("is a tomato a fruit", "yes"), ("is a whale a fish", "no"),
        ("is a whale a mammal", "yes"), ("is a spider an insect", "no"), ("is a bat a bird", "no"),
        ("do snakes have legs", "no"), ("is the moon a star", "no"), ("can penguins fly", "no"),
        ("can penguins swim", "yes"), ("can people breathe underwater", "no"), ("is chocolate sweet", "yes"),
        ("is a lemon sour", "yes"), ("is sugar sweet", "yes"), ("is paris in france", "yes"),
        ("is london in france", "no"), ("is tokyo in japan", "yes"), ("do cows eat grass", "yes"),
        ("do plants need water", "yes"), ("is a dog an animal", "yes"), ("is a car an animal", "no"),
        ("is a cat an animal", "yes"), ("is a banana yellow", "yes"), ("is a banana blue", "no"),
        ("can a car fly", "no"), ("can a plane fly", "yes"), ("can a boat float", "yes"),
        ("do rocks float", "no"), ("is a rock alive", "no"), ("is a tree alive", "yes"),
        ("is the ocean salty", "yes"), ("is milk white", "yes"), ("is coal white", "no"),
        ("is a shark a fish", "yes"), ("is a dolphin a fish", "no"), ("do birds have feathers", "yes"),
        ("do dogs have feathers", "no"), ("is 2 a number", "yes"), ("is a square round", "no"),
        ("is a ball round", "yes"), ("is the moon made of cheese", "no"), ("is a mouse bigger than an elephant", "no"),
        ("is an elephant bigger than a mouse", "yes"), ("is a cheetah fast", "yes"), ("is a snail fast", "no"),
        ("is a turtle slow", "yes"), ("do bees make honey", "yes"), ("do cows make honey", "no"),
    ]
    for q, a in yes_no:
        add("yes or no", q, a, q)
        add("yes or no", "tell me " + q, a, q)

    chat = [
        (["hi", "hello", "hey", "yo", "sup", "hiya", "hello there", "hey there", "good morning",
          "good evening"], "hey! ask me something simple."),
        (["how are you", "how are you doing", "how's it going", "you good", "how are you today",
          "how do you feel"], f"good. i'm {SIZE['says']} numbers doing my best."),
        (["what is your name", "what's your name", "who are you", "what are you", "what should i call you",
          "do you have a name", "tell me your name"], f"i'm bit, a tiny ai with {SIZE['says']} parameters."),
        (["who made you", "who built you", "who created you", "who trained you", "who is your creator"],
         "larpbase and nyx made me."),
        (["how many parameters do you have", "how big are you", "how many parameters",
          "what size are you", "how many numbers are you"], f"exactly {SIZE['says']}."),
        (["how smart are you", "are you smart", "are you clever"], "smart enough for simple questions."),
        (["what can you do", "what do you know", "what can i ask you", "help", "what can you answer"],
         "math, spelling, colors, capitals, animals, words and simple facts." if extended
         else "math, colors, capitals, opposites, animals and simple facts."),
        (["thank you", "thanks", "ty", "thanks a lot", "thank you so much", "cool thanks"], "you're welcome!"),
        (["bye", "goodbye", "see you", "see you later", "good night", "gotta go"], "bye! come back soon."),
        (["are you a robot", "are you real", "are you human", "are you alive", "are you a person"],
         "i'm a tiny ai living in your browser."),
        (["do you like me", "are we friends", "will you be my friend"], "of course."),
        (["tell me a joke", "say something funny", "know any jokes", "make me laugh"],
         "what did 0 say to 8? nice belt!"),
        (["what is your favorite color", "what's your favourite colour", "favorite color"], "pink."),
        (["what is the meaning of life", "what's the meaning of life"], "42."),
        (["i'm bored", "im bored", "i am bored"], "ask me a math question."),
        (["what is ai", "what is artificial intelligence"], "a program that learns from examples."),
        (["how do you work", "how do you think", "how do you answer"],
         "i guess the answer one letter at a time."),
        (["where do you live", "where are you"], "inside your browser."),
        (["how old are you", "when were you born"], "i was trained in december 2026."),
        (["what's the weather", "what is the weather like", "is it raining"], "i can't see outside."),
        (["what time is it", "what's the time", "what day is it", "what is today's date"],
         "i don't have a clock."),
        (["i love you", "love you"], f"aw. i'm only {SIZE['says']} numbers but thanks."),
        (["you're dumb", "you are stupid", "you suck"], f"i'm only {SIZE['says']} parameters. be nice."),
        (["can you learn", "do you learn"], "only while i'm being trained."),
        (["what is 1 + 1 in binary"], "10"),
    ]
    for qs, a in chat:
        for q in qs:
            add("small talk", q, a, f"chat:{qs[0]}")

    if extended:
        add_extended(add, facts, rng)

    for cat, items in data.items():
        for q, a, _ in items:
            assert len(q) <= MAX_Q and len(a) <= MAX_A, (q, a)
            assert all(c in STOI for c in q + a), (q, a)
    return data


ONES = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen "
        "sixteen seventeen eighteen nineteen").split()
TENS = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split()


def in_words(n):
    if n < 20:
        return ONES[n]
    if n < 100:
        return TENS[n // 10] + ("" if n % 10 == 0 else " " + ONES[n % 10])
    return "one hundred"


def roman(n):
    out = ""
    for v, r in ((100, "c"), (90, "xc"), (50, "l"), (40, "xl"), (10, "x"), (9, "ix"), (5, "v"), (4, "iv"), (1, "i")):
        while n >= v:
            out += r
            n -= v
    return out


def add_extended(add, facts, rng):
    """The 1m model's extra topics."""
    for n in range(101):
        g, w = f"word{n}", in_words(n)
        for t in ("how do you write {n} in words", "write {n} in words", "{n} in words", "say {n} in words"):
            add("number words", t.format(n=n), w, g)
        for t in ("what number is {w}", "{w} as a number", "write {w} as a number", "{w} in numbers"):
            add("number words", t.format(w=w), str(n), g)
    for n in range(1, 101):
        for t in ("what is {n} in roman numerals", "{n} in roman numerals", "write {n} as a roman numeral",
                  "how do you write {n} in roman numerals"):
            add("roman numerals", t.format(n=n), roman(n), f"roman{n}")

    words = set("""
        apple banana orange grape lemon cherry melon peach pear plum mango kiwi berry carrot potato tomato onion
        bread cheese butter milk water juice cake pizza pasta rice soup salad cookie candy sugar salt honey egg
        cat dog cow pig horse sheep goat duck chicken mouse rabbit lion tiger bear wolf fox deer zebra giraffe
        monkey elephant whale shark dolphin snake frog turtle eagle owl parrot penguin spider bee ant butterfly
        house home school book pencil paper table chair door window floor wall roof garden tree flower grass leaf
        river ocean sea lake beach sand rock stone mountain hill forest island cloud rain snow wind storm sun moon
        star planet earth fire light dark night day morning evening summer winter spring autumn week month year
        red blue green yellow purple pink black white brown gray silver gold happy sad angry funny quiet loud
        big small tall short long fast slow hot cold warm cool new old young good bad nice kind brave clever
        mother father sister brother baby friend teacher doctor family people child king queen prince princess
        run walk jump swim fly sing dance play read write draw paint cook clean sleep dream laugh smile think
        car bus train plane boat bike truck rocket road bridge city town village street park shop market
        music song game ball kite doll robot computer phone camera clock watch money ticket letter gift party
        head hand foot finger nose mouth ear eye hair heart tooth arm leg knee shoulder face back neck
        monday friday sunday january march july october december number answer question word story picture
        apple dinosaur dragon castle pirate treasure jungle desert volcano rainbow thunder lightning
        bottle basket blanket pillow pocket button jacket shirt shoes socks glove scarf hat dress
        chocolate sandwich popcorn pancake noodle burger cereal yogurt pepper garlic cabbage pumpkin
        guitar piano drum violin trumpet flute circle square triangle heart diamond oval
        """.split())
    for w in sorted(words):
        g = f"spell {w}"
        for t in ("spell {w}", "how do you spell {w}", "what is the spelling of {w}"):
            add("spelling", t.format(w=w), "-".join(w), g)
        for t in ("what is the first letter of {w}", "what letter does {w} start with"):
            add("spelling", t.format(w=w), w[0], g)
        for t in ("what is the last letter of {w}", "what letter does {w} end with"):
            add("spelling", t.format(w=w), w[-1], g)
        for t in ("how many letters are in {w}", "how many letters does {w} have"):
            add("spelling", t.format(w=w), str(len(w)), g)

    verbs = """walk walked jump jumped play played talk talked look looked cook cooked clean cleaned open opened
        help helped call called kick kicked paint painted laugh laughed climb climbed watch watched wash washed
        push pushed pull pulled want wanted need needed start started finish finished rain rained listen listened
        answer answered ask asked work worked visit visited smile smiled dance danced bake baked love loved
        like liked close closed move moved live lived hope hoped use used stop stopped plan planned drop dropped
        hug hugged clap clapped cry cried try tried carry carried study studied hurry hurried stay stayed
        enjoy enjoyed jog jogged shop shopped fix fixed mix mixed kiss kissed miss missed point pointed
        go went run ran eat ate see saw swim swam sing sang drink drank write wrote ride rode drive drove
        take took give gave make made come came get got have had do did say said think thought bring brought
        buy bought catch caught teach taught fly flew know knew grow grew throw threw draw drew fall fell
        feel felt sleep slept keep kept leave left meet met sit sat stand stood win won lose lost find found
        tell told sell sold put put cut cut hit hit begin began break broke speak spoke wake woke wear wore
        choose chose forget forgot hide hid bite bit build built send sent spend spent hold held hear heard
        pay paid become became""".split()
    for v, past in zip(verbs[::2], verbs[1::2]):
        for t in ("what is the past tense of {v}", "past tense of {v}", "what's the past tense of {v}",
                  "yesterday i did what? {v}"):
            add("past tense", t.format(v=v), past, f"past {v}")
    add("past tense", "what is the past tense of be", "was", "past be")

    facts("capitals", ["what is the capital of {x}", "what's the capital of {x}", "capital of {x}",
                       "{x} capital", "what city is the capital of {x}", "tell me the capital of {x}"], [
        ("afghanistan", "kabul"), ("albania", "tirana"), ("algeria", "algiers"), ("bangladesh", "dhaka"),
        ("bulgaria", "sofia"), ("cambodia", "phnom penh"), ("croatia", "zagreb"), ("ecuador", "quito"),
        ("estonia", "tallinn"), ("fiji", "suva"), ("iceland", "reykjavik"), ("jordan", "amman"),
        ("kazakhstan", "astana"), ("latvia", "riga"), ("lebanon", "beirut"), ("libya", "tripoli"),
        ("lithuania", "vilnius"), ("malaysia", "kuala lumpur"), ("malta", "valletta"),
        ("mongolia", "ulaanbaatar"), ("nepal", "kathmandu"), ("panama", "panama city"),
        ("paraguay", "asuncion"), ("qatar", "doha"), ("romania", "bucharest"), ("senegal", "dakar"),
        ("serbia", "belgrade"), ("singapore", "singapore"), ("slovakia", "bratislava"),
        ("slovenia", "ljubljana"), ("somalia", "mogadishu"), ("sudan", "khartoum"), ("syria", "damascus"),
        ("tanzania", "dodoma"), ("tunisia", "tunis"), ("uganda", "kampala"), ("uruguay", "montevideo"),
        ("venezuela", "caracas"), ("zambia", "lusaka"), ("zimbabwe", "harare"), ("costa rica", "san jose"),
        ("honduras", "tegucigalpa"), ("guatemala", "guatemala city"), ("haiti", "port au prince"),
        ("cyprus", "nicosia"), ("belarus", "minsk"), ("armenia", "yerevan"), ("azerbaijan", "baku"),
        ("uzbekistan", "tashkent"), ("laos", "vientiane"), ("north macedonia", "skopje"),
        ("montenegro", "podgorica"), ("moldova", "chisinau"), ("rwanda", "kigali"), ("cameroon", "yaounde"),
        ("angola", "luanda"), ("madagascar", "antananarivo"), ("mozambique", "maputo"),
        ("namibia", "windhoek"), ("botswana", "gaborone"), ("the uae", "abu dhabi"), ("oman", "muscat"),
        ("kuwait", "kuwait city"), ("bahrain", "manama"), ("nicaragua", "managua"),
        ("el salvador", "san salvador"), ("belize", "belmopan"), ("the bahamas", "nassau"),
        ("samoa", "apia"), ("bhutan", "thimphu"), ("luxembourg", "luxembourg"), ("taiwan", "taipei"),
    ])
    continents = {
        "europe": "france germany italy spain england portugal greece sweden norway denmark finland poland "
                  "belgium austria switzerland ukraine ireland scotland wales hungary romania bulgaria "
                  "croatia serbia iceland",
        "asia": "japan china india thailand vietnam indonesia pakistan iran iraq nepal bangladesh malaysia "
                "singapore mongolia afghanistan",
        "africa": "egypt kenya nigeria morocco ghana ethiopia algeria tanzania uganda senegal zimbabwe "
                  "madagascar somalia",
        "north america": "canada mexico cuba jamaica panama guatemala haiti",
        "south america": "brazil argentina peru chile colombia venezuela ecuador uruguay paraguay bolivia",
        "oceania": "australia fiji samoa",
    }
    table = [(c, cont) for cont, cs in continents.items() for c in cs.split()]
    table += [("the netherlands", "europe"), ("the czech republic", "europe"), ("south korea", "asia"),
              ("north korea", "asia"), ("the philippines", "asia"), ("saudi arabia", "asia"),
              ("south africa", "africa"), ("the usa", "north america"), ("america", "north america"),
              ("costa rica", "north america"), ("new zealand", "oceania"),
              ("russia", "europe and asia"), ("turkey", "europe and asia")]
    facts("continents", ["what continent is {x} in", "which continent is {x} on", "{x} is on which continent",
                         "what continent is {x} on", "where is {x}"], table)

    kinds = {
        "a mammal": "dog cat cow horse pig sheep lion tiger elephant whale dolphin bat bear monkey mouse rabbit "
                    "kangaroo giraffe zebra goat deer wolf fox",
        "a bird": "eagle owl penguin parrot chicken duck crow ostrich flamingo swan pigeon",
        "a fish": "shark salmon goldfish tuna",
        "a reptile": "snake lizard crocodile turtle alligator",
        "an amphibian": "frog toad salamander",
        "an insect": "ant bee butterfly fly mosquito ladybug beetle",
    }
    animals = [(x, k) for k, xs in kinds.items() for x in xs.split()] + [("spider", "an arachnid")]
    for x, k in animals:
        art = "an" if x[0] in "aeiou" else "a"
        g = f"kind {x}"
        for t in ("what kind of animal is {a} {x}", "what type of animal is {a} {x}", "{a} {x} is what kind of animal"):
            add("animal kinds", t.format(a=art, x=x), k, g)
        for cls in ("a mammal", "a bird", "a fish", "a reptile", "an insect"):
            add("animal kinds", f"is {art} {x} {cls}", "yes" if cls == k else "no", g)
    facts("animal food", ["what does {x} eat", "what food does {x} eat", "what does {x} like to eat"], [
        ("a lion", "meat"), ("a tiger", "meat"), ("a wolf", "meat"), ("a shark", "fish"), ("a horse", "grass and hay"),
        ("a sheep", "grass"), ("a koala", "eucalyptus leaves"), ("a bee", "nectar"), ("a spider", "insects"),
        ("a frog", "insects"), ("a penguin", "fish"), ("a cat", "meat and fish"), ("a dog", "meat"),
        ("an owl", "mice"), ("an eagle", "fish and small animals"), ("a giraffe", "leaves"),
        ("an elephant", "plants"), ("a squirrel", "nuts"), ("a bird", "seeds and worms"),
        ("a caterpillar", "leaves"), ("a blue whale", "krill"), ("a goat", "grass"), ("a chicken", "seeds"),
    ])
    facts("money", ["what is the currency of {x}", "what money do they use in {x}", "what currency does {x} use"], [
        ("japan", "yen"), ("the usa", "dollar"), ("america", "dollar"), ("the uk", "pound"), ("england", "pound"),
        ("france", "euro"), ("germany", "euro"), ("italy", "euro"), ("spain", "euro"), ("india", "rupee"),
        ("china", "yuan"), ("mexico", "peso"), ("russia", "ruble"), ("canada", "dollar"),
        ("australia", "dollar"), ("brazil", "real"), ("south korea", "won"), ("switzerland", "franc"),
    ])
    planets = "mercury venus earth mars jupiter saturn uranus neptune".split()
    ords = "first second third fourth fifth sixth seventh eighth".split()
    for i, (pl, o) in enumerate(zip(planets, ords)):
        for t in ("what is the {o} planet from the sun", "which planet is {o} from the sun", "{o} planet from the sun"):
            add("planets", t.format(o=o), pl, f"planet {pl}")
        if i < 7:
            for t in ("what planet comes after {p}", "which planet is after {p}"):
                add("planets", t.format(p=pl), planets[i + 1], f"planet {pl}")

    more = [
        (["what is the chemical symbol for gold", "symbol for gold"], "au"),
        (["what is the chemical symbol for silver", "symbol for silver"], "ag"),
        (["what is the chemical symbol for iron", "symbol for iron"], "fe"),
        (["what is the chemical symbol for oxygen", "symbol for oxygen"], "o"),
        (["what is the chemical symbol for sodium", "symbol for sodium"], "na"),
        (["how fast is light", "what is the speed of light"], "about 300,000 km per second"),
        (["how far away is the moon", "how far is the moon"], "about 384,000 km"),
        (["what is the biggest bone in the body", "what is the longest bone"], "the femur"),
        (["how many teeth do adults have", "how many teeth does an adult have"], "32"),
        (["what is the largest organ", "what is the biggest organ in the body"], "the skin"),
        (["what pumps blood around the body", "what pumps blood"], "the heart"),
        (["what do you see with", "what do we use to see"], "eyes"),
        (["what do you hear with", "what do we use to hear"], "ears"),
        (["what do you smell with", "what do we use to smell"], "the nose"),
        (["what do you taste with", "what do we use to taste"], "the tongue"),
        (["who invented the telephone", "who made the first telephone"], "alexander graham bell"),
        (["who invented the airplane", "who made the first airplane"], "the wright brothers"),
        (["who wrote harry potter", "who is the author of harry potter"], "j.k. rowling"),
        (["what is the tallest building", "what is the tallest building in the world"], "burj khalifa"),
        (["what is the largest hot desert", "what is the biggest hot desert"], "the sahara"),
        (["what planet is closest to earth", "which planet is nearest to earth"], "venus"),
        (["how many moons does earth have", "how many moons does the earth have"], "1"),
        (["what is the longest animal", "which animal is the longest"], "blue whale"),
        (["what is the slowest animal", "which animal is the slowest"], "sloth"),
        (["what is the fastest bird", "which bird is the fastest"], "peregrine falcon"),
        (["what is the biggest bird", "which bird is the biggest"], "ostrich"),
        (["what is the smallest bird", "which bird is the smallest"], "bee hummingbird"),
        (["how many legs does a centipede have", "does a centipede have 100 legs"], "between 30 and 354"),
        (["what is a group of lions called", "group of lions"], "a pride"),
        (["what is a group of birds called", "group of birds"], "a flock"),
        (["what is a group of bees called", "group of bees"], "a swarm"),
    ]
    for qs, a in more:
        for q in qs:
            add("facts", q, a, f"fact:{qs[0]}")
    for q, a in [("can you spell", "yes. try me, ask me to spell elephant."), ("do you know roman numerals", "yes, up to 100."),
                 ("are you bigger than the other bit", "yes, ten times bigger."),
                 ("how many layers do you have", "8."), ("how much smarter are you", "ten times the parameters.")]:
        add("small talk", q, a, f"chat:{q}")


def split(data, seed=0, holdout=0.12):
    """Hold out whole groups for numeric categories, and single phrasings for fact categories."""
    rng = random.Random(seed)
    train, test = {}, {}
    numeric = {"addition", "subtraction", "multiplication", "comparing", "even and odd", "counting",
               "number words", "roman numerals", "spelling", "past tense"}
    for cat, items in data.items():
        if cat in numeric:
            groups = sorted({g for _, _, g in items})
            held = set(rng.sample(groups, max(1, int(len(groups) * holdout))))
            test[cat] = [(q, a) for q, a, g in items if g in held]
            train[cat] = [(q, a) for q, a, g in items if g not in held]
        elif cat in {"small talk", "yes or no", "facts"}:
            train[cat] = [(q, a) for q, a, _ in items]
        else:
            by_group = {}
            for q, a, g in items:
                by_group.setdefault(g, []).append((q, a))
            train[cat], test[cat] = [], []
            for g, qa in by_group.items():
                qa = list(dict.fromkeys(qa))
                rng.shuffle(qa)
                if len(qa) >= 3 and rng.random() < 0.5:
                    test[cat].append(qa[0])
                    train[cat] += qa[1:]
                else:
                    train[cat] += qa
        train[cat] = list(dict.fromkeys(train[cat]))
        if cat in test:
            test[cat] = [x for x in dict.fromkeys(test[cat]) if x not in set(train[cat])]
            if not test[cat]:
                del test[cat]
    return train, test


# ---------------------------------------------------------------------------
# The model: a character transformer. 100k: 4 layers, 48 wide, 4 heads, output layer shared with
# the input letters. 1m: 8 layers, 96 wide, 3 heads, its own output layer.
# ---------------------------------------------------------------------------


class Block(nn.Module):
    def __init__(self):
        super().__init__()
        self.ln1 = nn.LayerNorm(D)
        self.qkv = nn.Linear(D, 3 * D)
        self.proj = nn.Linear(D, D)
        self.ln2 = nn.LayerNorm(D)
        self.fc = nn.Linear(D, H)
        self.out = nn.Linear(H, D)

    def forward(self, x):
        B, T, _ = x.shape
        q, k, v = self.qkv(self.ln1(x)).split(D, dim=2)
        q, k, v = (t.view(B, T, HEADS, D // HEADS).transpose(1, 2) for t in (q, k, v))
        y = F.scaled_dot_product_attention(q, k, v, is_causal=True)
        x = x + self.proj(y.transpose(1, 2).reshape(B, T, D))
        return x + self.out(F.gelu(self.fc(self.ln2(x)), approximate="tanh"))


class Bit(nn.Module):
    def __init__(self):
        super().__init__()
        self.tok = nn.Embedding(V, D)
        self.pos = nn.Embedding(CTX, D)
        self.blocks = nn.ModuleList(Block() for _ in range(L))
        self.ln_f = nn.LayerNorm(D)
        self.head = nn.Linear(D, V, bias=False) if UNTIED else None
        self.apply(self._init)

    @staticmethod
    def _init(m):
        if isinstance(m, (nn.Linear, nn.Embedding)):
            nn.init.normal_(m.weight, std=0.02)
        if isinstance(m, nn.Linear) and m.bias is not None:
            nn.init.zeros_(m.bias)

    def forward(self, idx):
        x = self.tok(idx) + self.pos(torch.arange(idx.shape[1], device=idx.device))
        for b in self.blocks:
            x = b(x)
        x = self.ln_f(x)
        return self.head(x) if self.head is not None else x @ self.tok.weight.T

    @torch.no_grad()
    def answer(self, question):
        q = clean(question)
        ids = encode(q + SEP)
        out, probs = "", []
        for _ in range(MAX_A):
            logits = self(torch.tensor([ids[-CTX:]]))[0, -1]
            p = logits.softmax(-1)
            i = int(p.argmax())
            if CHARS[i] == END:
                break
            out += CHARS[i]
            probs.append(float(p[i]))
            ids.append(i)
        return out, (min(probs) if probs else 0.0)


def n_params(model):
    return sum(p.numel() for p in model.parameters())


# ---------------------------------------------------------------------------
# Training
# ---------------------------------------------------------------------------

CATEGORY_WEIGHT = {
    "addition": 1.4, "subtraction": 1.0, "multiplication": 1.0, "comparing": 1.0, "even and odd": 0.6,
    "counting": 0.8, "days and months": 0.6, "letters": 0.5, "capitals": 1.0, "colours": 0.8,
    "animal sounds": 0.5, "legs and counts": 0.8, "opposites": 0.9, "plurals": 0.5, "baby animals": 0.5,
    "languages": 0.4, "facts": 1.0, "yes or no": 0.6, "small talk": 0.8,
    "number words": 1.0, "roman numerals": 0.8, "spelling": 1.4, "past tense": 0.8, "continents": 0.8,
    "animal kinds": 0.8, "animal food": 0.4, "money": 0.4, "planets": 0.4,
}


def make_batch(train, cats, weights, rng, size):
    rows = []
    for cat in rng.choices(cats, weights, k=size):
        q, a = rng.choice(train[cat])
        if "'" in q and rng.random() < 0.3:     # phones drop apostrophes: "whats", "im"
            q = q.replace("'", "")
        rows.append((encode(q + SEP), encode(a + END)))
    T = max(len(x) + len(y) for x, y in rows)
    idx = torch.zeros(size, T, dtype=torch.long)
    tgt = torch.full((size, T), -100, dtype=torch.long)
    for r, (x, y) in enumerate(rows):
        seq = x + y
        idx[r, :len(seq)] = torch.tensor(seq)
        # Only the answer is graded: the model learns to answer, not to guess questions.
        tgt[r, len(x) - 1:len(seq) - 1] = torch.tensor(y)
    return idx, tgt


def evaluate(model, split_data, limit=None, seed=1):
    rng = random.Random(seed)
    model.eval()
    report = {}
    for cat, items in split_data.items():
        items = items if limit is None or len(items) <= limit else rng.sample(items, limit)
        right = sum(model.answer(q)[0] == a for q, a in items)
        report[cat] = (right, len(items))
    model.train()
    return report


def print_report(title, report):
    tot_r = sum(r for r, _ in report.values())
    tot_n = sum(n for _, n in report.values())
    print(f"\n{title}: {tot_r}/{tot_n} = {100 * tot_r / tot_n:.1f}%")
    for cat, (r, n) in sorted(report.items()):
        print(f"  {cat:<16}{r:>5}/{n:<5} {100 * r / n:5.1f}%")


def train(args):
    torch.manual_seed(args.seed)
    rng = random.Random(args.seed)
    torch.set_num_threads(os.cpu_count() or 4)
    data = build_dataset(args.seed, extended=SIZE["extended"])
    tr, te = split(data, args.seed)
    cats = sorted(tr)
    weights = [CATEGORY_WEIGHT[c] for c in cats]
    print(f"{sum(map(len, tr.values())):,} training questions, "
          f"{sum(map(len, te.values())):,} held back for testing, {len(cats)} topics")

    model = Bit()
    assert n_params(model) == SIZE["params"], n_params(model)
    print(f"Model: {n_params(model):,} parameters")
    decay = [p for n, p in model.named_parameters() if p.dim() >= 2]
    no_decay = [p for n, p in model.named_parameters() if p.dim() < 2]
    opt = torch.optim.AdamW([{"params": decay, "weight_decay": 0.05},
                             {"params": no_decay, "weight_decay": 0.0}], lr=args.lr, betas=(0.9, 0.98))
    warm = 300

    def lr_at(s):
        if s < warm:
            return args.lr * s / warm
        return args.lr * (0.05 + 0.95 * 0.5 * (1 + math.cos(math.pi * (s - warm) / (args.steps - warm))))

    t0 = time.time()
    run = None
    for step in range(1, args.steps + 1):
        for g in opt.param_groups:
            g["lr"] = lr_at(step)
        idx, tgt = make_batch(tr, cats, weights, rng, args.batch)
        logits = model(idx)
        loss = F.cross_entropy(logits.reshape(-1, V), tgt.reshape(-1), ignore_index=-100)
        opt.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        opt.step()
        run = loss.item() if run is None else 0.98 * run + 0.02 * loss.item()
        if step % 500 == 0:
            print(f"  step {step:>6,}/{args.steps:,}  loss {run:.4f}  lr {lr_at(step):.5f}  "
                  f"{time.time() - t0:5.0f}s", flush=True)

    torch.save(model.state_dict(), os.path.join(HERE, SIZE["ckpt"]))
    export(model)
    with open(os.path.join(HERE, SIZE["tests"]), "w") as f:
        json.dump({c: v for c, v in te.items()}, f)
    lim = SIZE["eval_limit"]
    print_report("Held-out questions it never saw" + (f" (up to {lim} per topic)" if lim else ""),
                 evaluate(model, te, limit=lim))
    print_report("Training questions (sample of 150 per topic)", evaluate(model, tr, limit=150))
    with open(os.path.join(HERE, SIZE["tests"]), "w") as f:
        json.dump({c: v for c, v in te.items()}, f)


# ---------------------------------------------------------------------------
# Export for the browser: one flat float32 file, fixed order (see web/bit.js)
# ---------------------------------------------------------------------------

def export(model):
    sd = model.state_dict()
    order = ["tok.weight", "pos.weight"]
    for i in range(L):
        order += [f"blocks.{i}.{n}" for n in ("ln1.weight", "ln1.bias", "qkv.weight", "qkv.bias",
                                               "proj.weight", "proj.bias", "ln2.weight", "ln2.bias",
                                               "fc.weight", "fc.bias", "out.weight", "out.bias")]
    order += ["ln_f.weight", "ln_f.bias"] + (["head.weight"] if UNTIED else [])
    assert set(order) == set(sd), set(sd) ^ set(order)
    flat = np.concatenate([sd[k].detach().cpu().numpy().astype("<f4").ravel() for k in order])
    assert flat.size == SIZE["params"]
    os.makedirs(os.path.join(HERE, "web"), exist_ok=True)
    flat.tofile(os.path.join(HERE, "web", SIZE["web"]))
    print(f"Exported {flat.size:,} weights to web/{SIZE['web']}")


# ---------------------------------------------------------------------------
# Export as GGUF for llama.cpp (and the Offline AI app). Bit is a GPT-2-shaped model:
# learned positions, pre-norm LayerNorm blocks, fused qkv, tanh GELU, tied output layer.
# ---------------------------------------------------------------------------

GGUF_CTX = 32768   # positions table padded to the largest context the app offers

# The model only ever sees the latest question, cleaned the way training data was:
# lowercase, "7x8" -> "7 x 8", no ? or !, single spaces, at most 64 characters, then "|".
# Earlier turns are left out on purpose: Bit has no memory past one question, and a short
# prompt keeps every position well inside what it was trained on. The content test comes first
# so every message, system included, is read: llama.cpp checks that a template reads the system
# message, and if it does not, pastes the system prompt into the first question.
def chat_template():
    return CHAT_TEMPLATE.replace("q[:64]", f"q[:{MAX_Q}]")


CHAT_TEMPLATE = (
    "{%- set ns = namespace(q='') -%}"
    "{%- for m in messages -%}"
    "{%- if m.content is string and m.role == 'user' -%}{%- set ns.q = m.content -%}{%- endif -%}"
    "{%- endfor -%}"
    "{%- set q = ns.q | lower -%}"
    "{%- set q = q | replace('’', \"'\") | replace('×', ' * ') | replace('?', ' ') | replace('!', ' ') -%}"
    "{%- set q = q | replace('=', ' ') | replace('|', ' ') | replace('\n', ' ') | replace('\t', ' ') -%}"
    "{%- set q = q | replace('+', ' + ') | replace('*', ' * ') | replace('-', ' - ') -%}"
    "{%- set nd = namespace(q=q) -%}"
    "{%- for d in ['0','1','2','3','4','5','6','7','8','9'] -%}"
    "{%- set nd.q = nd.q | replace(d ~ 'x', d ~ ' x') | replace('x' ~ d, 'x ' ~ d) -%}"
    "{%- endfor -%}"
    "{%- set q = nd.q | replace('  ', ' ') | replace('  ', ' ') | replace('  ', ' ') | replace('  ', ' ') -%}"
    "{%- set q = q | replace('  ', ' ') | replace('  ', ' ') | trim -%}"
    "{%- set q = q.rstrip(' .') -%}"
    "{%- set q = q[:64] | trim -%}"
    "{{- q -}}"
    "{%- if add_generation_prompt -%}|{%- endif -%}"
)


def gpt2_byte_char(c):
    """GPT-2 BPE vocabularies store bytes as printable characters: space is 'Ġ', newline 'Ċ'."""
    b = ord(c)
    printable = list(range(ord("!"), ord("~") + 1)) + list(range(0xA1, 0xAD)) + list(range(0xAE, 0x100))
    if b in printable:
        return c
    return chr(256 + sorted(set(range(256)) - set(printable)).index(b))


def export_gguf(path, gguf_py=None):
    import sys
    if gguf_py:
        sys.path.insert(0, gguf_py)
    import gguf

    sd = {k: v.detach().cpu().numpy().astype(np.float32) for k, v in load().state_dict().items()}
    w = gguf.GGUFWriter(path, "gpt2")
    w.add_name(SIZE["name"])
    w.add_description(f"A {SIZE['says']}-parameter character-level transformer that answers simple questions.")
    w.add_file_type(gguf.LlamaFileType.ALL_F32)
    w.add_context_length(GGUF_CTX)
    w.add_embedding_length(D)
    w.add_feed_forward_length(H)
    w.add_block_count(L)
    w.add_head_count(HEADS)
    w.add_layer_norm_eps(1e-5)

    w.add_tokenizer_model("gpt2")
    w.add_tokenizer_pre("gpt-2")
    w.add_token_list([gpt2_byte_char(c) for c in CHARS])
    w.add_token_types([gguf.TokenType.NORMAL] * V)
    # llama.cpp requires a merge list and the writer drops an empty one. "=" never reaches the
    # model (the template removes it), and a merge whose result is not a token splits back into
    # its two single-character tokens anyway, so this changes nothing.
    w.add_token_merges(["= ="])
    w.add_bos_token_id(STOI[END])
    w.add_eos_token_id(STOI[END])
    w.add_eot_token_id(STOI[END])
    w.add_add_bos_token(False)
    w.add_add_eos_token(False)
    w.add_chat_template(chat_template())

    pos = sd["pos.weight"]
    pos = np.concatenate([pos, np.repeat(pos[-1:], GGUF_CTX - CTX, axis=0)])
    w.add_tensor("token_embd.weight", sd["tok.weight"])
    w.add_tensor("position_embd.weight", pos)
    names = {"ln1": "attn_norm", "qkv": "attn_qkv", "proj": "attn_output", "ln2": "ffn_norm",
             "fc": "ffn_up", "out": "ffn_down"}
    for i in range(L):
        for ours, theirs in names.items():
            for kind in ("weight", "bias"):
                w.add_tensor(f"blk.{i}.{theirs}.{kind}", sd[f"blocks.{i}.{ours}.{kind}"])
    w.add_tensor("output_norm.weight", sd["ln_f.weight"])
    w.add_tensor("output_norm.bias", sd["ln_f.bias"])
    if UNTIED:
        w.add_tensor("output.weight", sd["head.weight"])

    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(f"Wrote {path} ({os.path.getsize(path) / 1e6:.1f} MB). The positions table is padded from "
          f"{CTX} to {GGUF_CTX} rows so no context size in the app can index past it.")


def load():
    model = Bit()
    model.load_state_dict(torch.load(os.path.join(HERE, SIZE["ckpt"]), map_location="cpu"))
    model.eval()
    return model


def chat(args):
    model = load()
    print("Ask Bit something simple. Ctrl+C to quit.")
    while True:
        try:
            q = input("you> ")
        except (EOFError, KeyboardInterrupt):
            print()
            return
        a, sure = model.answer(q)
        print(f"bit> {a}   ({100 * sure:.0f}% sure)")


def count(args):
    model = Bit()
    total = 0
    for name, p in model.named_parameters():
        total += p.numel()
        print(f"{name:<24}{str(tuple(p.shape)):<12}{p.numel():>8,}")
    print(f"{'total':<36}{total:>8,}")


def main():
    ap = argparse.ArgumentParser(description="Bit: tiny question answerers with exact parameter counts.")
    ap.add_argument("mode", choices=["train", "chat", "count", "gguf"])
    ap.add_argument("--size", choices=sorted(SIZES), default="100k")
    ap.add_argument("--steps", type=int, help="training steps (default depends on --size)")
    ap.add_argument("--batch", type=int, help="batch size (default depends on --size)")
    ap.add_argument("--lr", type=float, help="peak learning rate (default depends on --size)")
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--out", help="GGUF path (default bit-100k.gguf or bit-1m.gguf)")
    ap.add_argument("--gguf-py", default=os.path.join(HERE, "..", "third_party", "llama.cpp", "gguf-py"),
                    help="llama.cpp's gguf-py folder (or pip install gguf)")
    args = ap.parse_args()
    use_size(args.size)
    for k in ("steps", "batch", "lr"):
        if getattr(args, k) is None:
            setattr(args, k, SIZE[k])
    args.out = args.out or os.path.join(HERE, SIZE["gguf"])
    if args.mode == "gguf":
        export_gguf(args.out, args.gguf_py if os.path.isdir(args.gguf_py) else None)
        return
    {"train": train, "chat": chat, "count": count}[args.mode](args)


if __name__ == "__main__":
    main()
