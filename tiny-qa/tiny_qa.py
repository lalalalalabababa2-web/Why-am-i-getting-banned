#!/usr/bin/env python3
"""
Bit: a tiny AI with exactly 100,000 parameters that answers simple questions.

A character-level transformer (GPT-style, 4 layers, 48 wide) trained from scratch on
generated questions: arithmetic, comparisons, counting, capitals, colours, animals,
opposites, plurals, simple facts and some small talk. It reads your question one
character at a time and writes the answer one character at a time.

Python 3.9+, PyTorch, NumPy.

    python3 tiny_qa.py train       build the dataset, train, test, export web/brain.bin
    python3 tiny_qa.py chat        ask it questions in the terminal
    python3 tiny_qa.py count       list all 100,000 parameters
    python3 tiny_qa.py gguf        write bit-100k.gguf for llama.cpp / the Offline AI app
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
CTX = 130          # characters of context
MAX_Q = 64         # longest question it reads
MAX_A = 64         # longest answer it writes (64 + 1 + 64 + 1 = 130)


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


def build_dataset(seed=0):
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
    for a in range(21):
        for b in range(21):
            for t in add_t:
                add("addition", t.format(a=a, b=b), str(a + b), f"add{a},{b}")
            if b <= a:
                for t in sub_t:
                    add("subtraction", t.format(a=a, b=b), str(a - b), f"sub{a},{b}")
            if a <= 12 and b <= 12:
                for t in mul_t:
                    add("multiplication", t.format(a=a, b=b), str(a * b), f"mul{a},{b}")

    for a in range(51):
        for b in range(51):
            if a == b:
                continue
            g = f"cmp{a},{b}"
            add("comparing", f"which is bigger {a} or {b}", str(max(a, b)), g)
            add("comparing", f"which is smaller {a} or {b}", str(min(a, b)), g)
            add("comparing", f"which is more {a} or {b}", str(max(a, b)), g)
            add("comparing", f"is {a} bigger than {b}", "yes" if a > b else "no", g)
            add("comparing", f"is {a} less than {b}", "yes" if a < b else "no", g)

    for n in range(101):
        g = f"num{n}"
        for t in ("is {n} even", "is {n} an even number"):
            add("even and odd", t.format(n=n), "yes" if n % 2 == 0 else "no", g)
        for t in ("is {n} odd", "is {n} an odd number"):
            add("even and odd", t.format(n=n), "yes" if n % 2 else "no", g)
        if n < 100:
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
          "how do you feel"], "good. i'm 100,000 numbers doing my best."),
        (["what is your name", "what's your name", "who are you", "what are you", "what should i call you",
          "do you have a name", "tell me your name"], "i'm bit, a tiny ai with 100,000 parameters."),
        (["who made you", "who built you", "who created you", "who trained you", "who is your creator"],
         "larpbase and nyx made me."),
        (["how many parameters do you have", "how big are you", "how many parameters",
          "what size are you", "how many numbers are you"], "exactly 100,000."),
        (["how smart are you", "are you smart", "are you clever"], "smart enough for simple questions."),
        (["what can you do", "what do you know", "what can i ask you", "help", "what can you answer"],
         "math, colors, capitals, opposites, animals and simple facts."),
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
        (["i love you", "love you"], "aw. i'm only 100,000 numbers but thanks."),
        (["you're dumb", "you are stupid", "you suck"], "i'm only 100,000 parameters. be nice."),
        (["can you learn", "do you learn"], "only while i'm being trained."),
        (["what is 1 + 1 in binary"], "10"),
    ]
    for qs, a in chat:
        for q in qs:
            add("small talk", q, a, f"chat:{qs[0]}")

    for cat, items in data.items():
        for q, a, _ in items:
            assert len(q) <= MAX_Q and len(a) <= MAX_A, (q, a)
    return data


def split(data, seed=0, holdout=0.12):
    """Hold out whole groups for numeric categories, and single phrasings for fact categories."""
    rng = random.Random(seed)
    train, test = {}, {}
    numeric = {"addition", "subtraction", "multiplication", "comparing", "even and odd", "counting"}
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
# The model: 4-layer character transformer, 48 wide, 4 heads, 130 context.
# 100,000 parameters exactly.
# ---------------------------------------------------------------------------

V, D, L, H, HEADS = len(CHARS), 48, 4, 136, 4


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
        return self.ln_f(x) @ self.tok.weight.T     # output layer shares the input embedding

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
    data = build_dataset(args.seed)
    tr, te = split(data, args.seed)
    cats = sorted(tr)
    weights = [CATEGORY_WEIGHT[c] for c in cats]
    print(f"{sum(map(len, tr.values())):,} training questions, "
          f"{sum(map(len, te.values())):,} held back for testing, {len(cats)} topics")

    model = Bit()
    assert n_params(model) == 100_000, n_params(model)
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

    torch.save(model.state_dict(), os.path.join(HERE, "bit.pt"))
    export(model)
    print_report("Held-out questions it never saw", evaluate(model, te))
    print_report("Training questions (sample of 150 per topic)", evaluate(model, tr, limit=150))
    with open(os.path.join(HERE, "test_questions.json"), "w") as f:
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
    order += ["ln_f.weight", "ln_f.bias"]
    assert set(order) == set(sd), set(sd) ^ set(order)
    flat = np.concatenate([sd[k].detach().cpu().numpy().astype("<f4").ravel() for k in order])
    assert flat.size == 100_000
    os.makedirs(os.path.join(HERE, "web"), exist_ok=True)
    flat.tofile(os.path.join(HERE, "web", "brain.bin"))
    print(f"Exported {flat.size:,} weights to web/brain.bin")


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
    w.add_name("Bit 100K")
    w.add_description("A 100,000-parameter character-level transformer that answers simple questions.")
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
    w.add_chat_template(CHAT_TEMPLATE)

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

    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(f"Wrote {path} ({os.path.getsize(path) / 1e6:.1f} MB). The positions table is padded from "
          f"{CTX} to {GGUF_CTX} rows so no context size in the app can index past it.")


def load():
    model = Bit()
    model.load_state_dict(torch.load(os.path.join(HERE, "bit.pt"), map_location="cpu"))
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
    ap = argparse.ArgumentParser(description="Bit: a 100,000-parameter question answerer.")
    ap.add_argument("mode", choices=["train", "chat", "count", "gguf"])
    ap.add_argument("--steps", type=int, default=9_000)
    ap.add_argument("--batch", type=int, default=192)
    ap.add_argument("--lr", type=float, default=3e-3)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--out", default=os.path.join(HERE, "bit-100k.gguf"))
    ap.add_argument("--gguf-py", default=os.path.join(HERE, "..", "third_party", "llama.cpp", "gguf-py"),
                    help="llama.cpp's gguf-py folder (or pip install gguf)")
    args = ap.parse_args()
    if args.mode == "gguf":
        export_gguf(args.out, args.gguf_py if os.path.isdir(args.gguf_py) else None)
        return
    {"train": train, "chat": chat, "count": count}[args.mode](args)


if __name__ == "__main__":
    main()
