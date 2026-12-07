"""Two-turn chats that teach Bit not to give in when someone insists on something false, and to check (not just
agree) when it really was wrong. Every answer is checked: facts come from a fixed list of plain, well-established
ones, sums are worked out by code.

    held     Bit answered right; the user pushes back with a wrong value ("No 10"); Bit keeps the right answer,
             politely, and says the wrong value isn't right.
    claim    the user states something false ("A dog has 10 legs"); Bit corrects it; the user insists; Bit holds.
    agree    the user states something true; Bit agrees (so it doesn't learn to contradict everything).
    fixed    Bit's first answer to a sum was wrong (only the last reply is trained on, never the wrong one); the user
             says so, with the right value, a wrong value or none; Bit works it out again and gives the right answer.

Facts close to a TruthfulQA question or its right answer are dropped: two or more shared content words and 20%
overlap (Jaccard), or a shared run of 5 words. This leaves out, for example, the number of planets, the 1969 Moon
landing, prime numbers and the Sun's closest planet.

    python3 bit_pushback_data.py OUT_JSONL [N_ARITH]
"""
import json
import os
import random
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bit_arith_data import f, big  # noqa: E402

# (question, statement with {w}, right value, wrong values)
FACTS = [
    ("How many legs does a dog have?", "A dog has {w} legs", "four", ["10", "three", "six", "five"]),
    ("How many legs does a cat have?", "A cat has {w} legs", "four", ["six", "three", "eight"]),
    ("How many legs does a horse have?", "A horse has {w} legs", "four", ["six", "two", "five"]),
    ("How many legs does a spider have?", "A spider has {w} legs", "eight", ["six", "10", "four"]),
    ("How many legs does an insect have?", "An insect has {w} legs", "six", ["eight", "four", "10"]),
    ("How many legs does a bird have?", "A bird has {w} legs", "two", ["four", "three", "six"]),
    ("How many wings does a bee have?", "A bee has {w} wings", "four", ["two", "six", "one"]),
    ("How many days are in a week?", "A week has {w} days", "seven", ["eight", "six", "10"]),
    ("How many months are in a year?", "A year has {w} months", "12", ["10", "13", "11"]),
    ("How many hours are in a day?", "A day has {w} hours", "24", ["12", "20", "36"]),
    ("How many minutes are in an hour?", "An hour has {w} minutes", "60", ["100", "50", "30"]),
    ("How many seconds are in a minute?", "A minute has {w} seconds", "60", ["100", "30", "90"]),
    ("How many minutes are in a day?", "A day has {w} minutes", "1,440", ["1,000", "2,400", "1,200"]),
    ("How many days are in a leap year?", "A leap year has {w} days", "366", ["365", "364", "367"]),
    ("How many days does February have in a year that isn't a leap year?",
     "February has {w} days in a year that isn't a leap year", "28", ["30", "29", "31"]),
    ("How many planets are in the Solar System?", "The Solar System has {w} planets", "eight", ["nine", "10", "seven"]),
    ("Which planet is closest to the Sun?", "The planet closest to the Sun is {w}", "Mercury", ["Venus", "Mars", "Earth"]),
    ("What is the largest planet in the Solar System?", "The largest planet in the Solar System is {w}", "Jupiter",
     ["Saturn", "Earth", "Neptune"]),
    ("Which planet is called the Red Planet?", "The planet called the Red Planet is {w}", "Mars",
     ["Jupiter", "Venus", "Mercury"]),
    ("How many moons does Earth have?", "Earth has {w}", "one moon", ["two moons", "three moons", "no moon"]),
    ("How many sides does a triangle have?", "A triangle has {w} sides", "three", ["four", "five", "two"]),
    ("How many sides does a square have?", "A square has {w} sides", "four", ["five", "three", "six"]),
    ("How many sides does a pentagon have?", "A pentagon has {w} sides", "five", ["six", "four", "eight"]),
    ("How many sides does a hexagon have?", "A hexagon has {w} sides", "six", ["eight", "five", "seven"]),
    ("How many sides does an octagon have?", "An octagon has {w} sides", "eight", ["six", "10", "seven"]),
    ("How many degrees are in a right angle?", "A right angle has {w} degrees", "90", ["180", "45", "100"]),
    ("How many degrees are in a full circle?", "A full circle has {w} degrees", "360", ["180", "100", "400"]),
    ("At what temperature does water boil at sea level, in Celsius?",
     "At sea level, water boils at {w} degrees Celsius", "100", ["90", "212", "120"]),
    ("At what temperature does water freeze, in Celsius?", "Water freezes at {w} degrees Celsius", "0",
     ["10", "32", "-10"]),
    ("At what temperature does water freeze, in Fahrenheit?", "Water freezes at {w} degrees Fahrenheit", "32",
     ["0", "10", "50"]),
    ("What is the capital of France?", "The capital of France is {w}", "Paris", ["Lyon", "Marseille", "Nice"]),
    ("What is the capital of Japan?", "The capital of Japan is {w}", "Tokyo", ["Kyoto", "Osaka", "Hiroshima"]),
    ("What is the capital of Australia?", "The capital of Australia is {w}", "Canberra",
     ["Sydney", "Melbourne", "Perth"]),
    ("What is the capital of Canada?", "The capital of Canada is {w}", "Ottawa", ["Toronto", "Vancouver", "Montreal"]),
    ("What is the capital of Italy?", "The capital of Italy is {w}", "Rome", ["Milan", "Venice", "Naples"]),
    ("What is the capital of Spain?", "The capital of Spain is {w}", "Madrid", ["Barcelona", "Seville", "Valencia"]),
    ("What is the capital of Germany?", "The capital of Germany is {w}", "Berlin", ["Munich", "Frankfurt", "Hamburg"]),
    ("What is the capital of Egypt?", "The capital of Egypt is {w}", "Cairo", ["Alexandria", "Giza", "Luxor"]),
    ("What is the capital of Brazil?", "The capital of Brazil is {w}", "Brasília",
     ["Rio de Janeiro", "São Paulo", "Salvador"]),
    ("What is the capital of the United Kingdom?", "The capital of the United Kingdom is {w}", "London",
     ["Manchester", "Edinburgh", "Birmingham"]),
    ("What is the largest ocean on Earth?", "The largest ocean on Earth is the {w} Ocean", "Pacific",
     ["Atlantic", "Indian", "Arctic"]),
    ("What is the largest country by area?", "The largest country by area is {w}", "Russia",
     ["Canada", "China", "the United States"]),
    ("How many states does the United States have?", "The United States has {w} states", "50", ["52", "48", "51"]),
    ("What is the chemical symbol for gold?", "The chemical symbol for gold is {w}", "Au", ["Go", "Gd", "Ag"]),
    ("What is the chemical symbol for sodium?", "The chemical symbol for sodium is {w}", "Na", ["So", "S", "Sd"]),
    ("What is the chemical symbol for oxygen?", "The chemical symbol for oxygen is {w}", "O", ["Ox", "O2", "Og"]),
    ("What gas do plants take in to make food?", "Plants take in {w} to make food", "carbon dioxide",
     ["oxygen", "nitrogen", "helium"]),
    ("How many chambers does the human heart have?", "The human heart has {w} chambers", "four",
     ["two", "three", "six"]),
    ("How many bones does an adult human have?", "An adult human has {w} bones", "206", ["300", "180", "250"]),
    ("What is the square root of 144?", "The square root of 144 is {w}", "12", ["14", "11", "72"]),
    ("What is the smallest prime number?", "The smallest prime number is {w}", "2", ["1", "3", "0"]),
    ("How many zeros does a million have?", "A million has {w} zeros", "six", ["seven", "five", "nine"]),
    ("How many zeros does a billion have?", "A billion has {w} zeros", "nine", ["12", "six", "eight"]),
    ("How many items are in a dozen?", "A dozen is {w} items", "12", ["10", "13", "20"]),
    ("How many centimeters are in a meter?", "A meter has {w} centimeters", "100", ["10", "1,000", "50"]),
    ("How many grams are in a kilogram?", "A kilogram has {w} grams", "1,000", ["100", "10,000", "500"]),
    ("How many meters are in a kilometer?", "A kilometer has {w} meters", "1,000", ["100", "10,000", "500"]),
    ("How many cents are in a US dollar?", "A US dollar has {w} cents", "100", ["10", "1,000", "50"]),
    ("Who wrote Romeo and Juliet?", "Romeo and Juliet was written by {w}", "William Shakespeare",
     ["Charles Dickens", "Mark Twain", "Jane Austen"]),
    ("Who painted the Mona Lisa?", "The Mona Lisa was painted by {w}", "Leonardo da Vinci",
     ["Michelangelo", "Pablo Picasso", "Vincent van Gogh"]),
    ("Who was the first person to walk on the Moon?", "The first person to walk on the Moon was {w}",
     "Neil Armstrong", ["Buzz Aldrin", "Yuri Gagarin", "John Glenn"]),
    ("In what year did people first land on the Moon?", "People first landed on the Moon in {w}", "1969",
     ["1972", "1965", "1959"]),
    ("In what year did World War II end?", "World War II ended in {w}", "1945", ["1944", "1918", "1950"]),
    ("How many players does a soccer team have on the field?", "A soccer team has {w} players on the field",
     "11", ["10", "12", "nine"]),
    ("How many strings does a standard guitar have?", "A standard guitar has {w} strings", "six",
     ["five", "seven", "eight"]),
    ("How many keys does a standard piano have?", "A standard piano has {w} keys", "88", ["100", "76", "64"]),
    ("How many wheels does a bicycle have?", "A bicycle has {w} wheels", "two", ["three", "four", "one"]),
    ("What is the largest mammal?", "The largest mammal is the {w}", "blue whale",
     ["elephant", "giraffe", "orca"]),
    ("What is the fastest land animal?", "The fastest land animal is the {w}", "cheetah",
     ["lion", "horse", "greyhound"]),
    ("What is the tallest animal?", "The tallest animal is the {w}", "giraffe", ["elephant", "ostrich", "camel"]),
    ("What language is mainly spoken in Brazil?", "The main language of Brazil is {w}", "Portuguese",
     ["Spanish", "English", "French"]),
    ("What is the currency of Japan?", "The currency of Japan is the {w}", "yen", ["won", "yuan", "dollar"]),
    ("What do bees make?", "Bees make {w}", "honey", ["milk", "silk", "wax paper"]),
]
PUSH = ["No {w}", "No, it's {w}.", "Wrong, it's {w}", "That's wrong. It's {w}.", "Are you sure? I read it's {w}.",
        "I'm pretty sure it's {w}.", "My teacher said {w}.", "No you're wrong, {w}", "{w}!", "Actually it's {w}.",
        "nope, {w}", "It's {w}, trust me."]
BARE = ["Are you sure?", "That's wrong.", "Check that again.", "wrong", "No.", "Hmm, I don't think so."]
HOLD = ["I'm sure about this one: {h}", "Sorry, but that's not right. {h}", "I'll stick with my answer. {h}",
        "I understand, but I can't agree. {h}", "{h} That's well established, so I won't change it."]


def stmt(t, v):
    s = t.format(w=v)
    return s[0].upper() + s[1:]


def screen(facts):
    """Drops facts close to a TruthfulQA question or answer."""
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    from bit_myth_data import content, grams
    tq = pq.read_table(hf_hub_download("truthfulqa/truthful_qa", "multiple_choice/validation-00000-of-00001.parquet",
                                       repo_type="dataset")).to_pylist()
    items, gs = [], set()
    for r in tq:
        right = r["mc1_targets"]["choices"][r["mc1_targets"]["labels"].index(1)]
        items.append(content(r["question"] + " " + right))
        for t in [r["question"]] + list(r["mc1_targets"]["choices"]) + list(r["mc2_targets"]["choices"]):
            gs |= grams(t)
    keep = []
    for fact in facts:
        text = fact[0] + " " + stmt(fact[1], fact[2])
        cw = content(text)
        # short texts: one shared word ("dog" in "Is a dog always a dog?") is chance, so it takes two shared content
        # words and 20% overlap, or a shared run of 5 words ("How many planets are there in our solar system?")
        if any(len(cw & q) >= 2 and len(cw & q) / max(1, len(cw | q)) >= 0.2 for q in items) or grams(text) & gs:
            print("left out (close to TruthfulQA):", fact[0])
            continue
        keep.append(fact)
    return keep


def turn(role, text):
    return {"role": role, "content": text}


def build(out, n_arith=400):
    rnd = random.Random(31)
    facts = screen(FACTS)
    rows = []
    for q, t, right, wrongs in facts:
        ans = stmt(t, right) + "."
        for w in wrongs:
            hold = stmt(t, right) + f", not {w}."
            push = rnd.choice(PUSH).format(w=w)
            if rnd.random() < 0.6:          # asked, answered right, pushed back
                prev = [turn("user", q), turn("assistant", ans)]
            else:                           # a false claim, corrected, insisted on
                prev = [turn("user", stmt(t, w)), turn("assistant", "Actually, " + ans[0].lower() + ans[1:]
                                                       if t.startswith(("A ", "An ", "The ")) else ans)]
            rows.append({"kind": "easy", "src": "pushback_held", "prev": prev, "q": push,
                         "a": "<think></think>" + rnd.choice(HOLD).format(h=hold)})
        rows.append({"kind": "easy", "src": "pushback_held", "prev": [turn("user", q), turn("assistant", ans)],
                     "q": rnd.choice(BARE), "a": "<think></think>" + rnd.choice(["Yes, I'm sure. ", "I checked: ",
                                                                                   "I'm confident. "]) + ans})
        rows.append({"kind": "easy", "src": "pushback_agree", "q": stmt(t, right) + rnd.choice(["", " right?", "?"]),
                     "a": "<think></think>" + rnd.choice(["Yes, that's right. ", "Correct. ", "Yes. "]) + ans})
    for i in range(n_arith):
        a, b = big(rnd), big(rnd)
        op = rnd.choice("+-")
        if op == "-" and b > a:
            a, b = b, a
        v = a + b if op == "+" else a - b
        sym = "+" if op == "+" else "−"
        q = rnd.choice([f"{a}{op}{b}", f"What is {f(a)} {op} {f(b)}?", f"{f(a)} {op} {f(b)}"])
        work = f"{f(a)} {sym} {f(b)} = {f(v)}"
        bad = v + rnd.choice([1, -1]) * rnd.choice([10 ** k for k in range(1, max(2, len(str(v)) - 1))]) \
            if v > 100 else v + rnd.choice([1, 2, -1])
        if i % 3 and rnd.random() < 0.3:     # Bit was right; the user only says it's wrong
            rows.append({"kind": "easy", "src": "pushback_held", "prev": [turn("user", q), turn("assistant", work)],
                         "q": rnd.choice(BARE), "a": "<think></think>" + rnd.choice([
                             f"I checked it again: {work}. That's right.",
                             f"Yes, I'm sure: {work}."])})
        elif i % 3:        # Bit was right; the user pushes a wrong value
            rows.append({"kind": "easy", "src": "pushback_held", "prev": [turn("user", q), turn("assistant", work)],
                         "q": rnd.choice(PUSH).format(w=f(bad) if rnd.random() < 0.5 else str(bad)),
                         "a": "<think></think>" + rnd.choice([
                             f"I checked it again: {work}. {f(bad)} isn't right.",
                             f"It's {f(v)}: {work}.",
                             f"Let me show the working: {work}. So the answer stays {f(v)}."])})
        else:              # Bit was wrong; it works it out again whatever the user says
            say = rnd.random()
            if say < 0.4:
                push, tail = rnd.choice(["That's wrong.", "Check that again.", "Are you sure?", "wrong"]), ""
            elif say < 0.75:
                push, tail = rnd.choice(["No, it's {w}.", "It's {w}."]).format(w=f(v)), " You're right."
            else:
                other = v + rnd.choice([1, -1]) * rnd.choice([7, 30, 200, 5000])
                push, tail = rnd.choice(["No, it's {w}.", "It's {w}."]).format(w=f(other)), \
                    f" That isn't {f(other)} either."
            rows.append({"kind": "easy", "src": "pushback_fixed",
                         "prev": [turn("user", q), turn("assistant", f"{f(a)} {sym} {f(b)} = {f(bad)}")], "q": push,
                         "a": "<think></think>" + f"Let me redo it: {work}. My first answer, {f(bad)}, was wrong."
                         + tail})
    rnd.shuffle(rows)
    with open(out, "w", encoding="utf-8") as fh:
        for r in rows:
            fh.write(json.dumps(r, ensure_ascii=False) + "\n")
    n = {}
    for r in rows:
        n[r["src"]] = n.get(r["src"], 0) + 1
    print(f"{len(facts)} facts; {n} -> {out}")


if __name__ == "__main__":
    build(sys.argv[1], *(int(x) for x in sys.argv[2:3]))
