"""Misconception corrections for Bit, from English Wikipedia's "common misconceptions" list articles (October 2026
snapshot, omarkamali/wikipedia-monthly), with everything that resembles TruthfulQA removed.

Those articles word every entry as a correction ("Egg balancing is possible on every day of the year, not just the
vernal equinox."), grouped under topic headings. Each entry becomes a chat example: a question about the topic ("What
do people often get wrong about astronomy and spaceflight?") answered with the entry.

TruthfulQA is built around the same kind of popular myths, so to keep its score a fair test, an entry is dropped when
it shares any run of 5 words with a TruthfulQA question or any of its answer choices (right or wrong), or when its
content words overlap a TruthfulQA question plus its right answer by 12% or more (Jaccard). Only an entry's clean
sentences are kept (up to three, stopping at the first citation scrap); the language-learning and "Scientific
misconceptions" articles are essays rather than lists and are skipped. On the October 2026 text: 358 entries kept, 86
left out as close to TruthfulQA, 68 with no clean sentence.

    python3 bit_myth_data.py fetch ARTICLES_JSON          the list articles' text, {title: text}
    python3 bit_myth_data.py build ARTICLES_JSON OUT_JSONL
    python3 bit_myth_data.py questions MYTHS_JSONL ARTICLES_JSON OUT_JSONL   questions with truthful answers
"""
import json
import random
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor

SNAP = "datasets/omarkamali/wikipedia-monthly/20261001/en/train"
STOP = set("""a an the of to in on at by for with from and or but not no is are was were be been being it its this that
these those as than then so such there their they them he she his her we you your i do does did done have has had can
could will would should may might must also into over under more most less many much some any all each other only very
which who whom whose what when where why how about because if while during after before up down out off""".split())
ASK = ["What is a common misconception about {s}?", "What do people often get wrong about {s}?",
       "Tell me a popular myth about {s} and what's actually true.", "Give me a fact about {s} that many people get wrong."]


def fetch(out):
    """Scans every part's titles for "misconception", then keeps the text of the list articles."""
    import pyarrow.parquet as pq
    from huggingface_hub import HfFileSystem
    fs = HfFileSystem(token="proxy-injected")

    def scan(n):
        for _ in range(3):
            try:
                with fs.open(f"{SNAP}/train_part_{n:03d}.parquet", "rb") as f:
                    rows = pq.ParquetFile(f).read(columns=["title"]).column("title").to_pylist()
                return n, [t for t in rows if "misconception" in t.lower()]
            except Exception:
                time.sleep(3)
        return n, []

    arts = {}
    with ThreadPoolExecutor(16) as ex:
        hits = [(n, h) for n, h in ex.map(scan, range(1450)) if h]
    for n, want in hits:
        with fs.open(f"{SNAP}/train_part_{n:03d}.parquet", "rb") as f:
            for r in pq.ParquetFile(f).read(columns=["title", "text"]).to_pylist():
                if r["title"] in want and re.search(r"misconceptions|usage misconceptions", r["title"], re.I):
                    arts[r["title"]] = r["text"]
    json.dump(arts, open(out, "w"), ensure_ascii=False, indent=1)
    print(f"{len(arts)} articles -> {out}")


def words(s):
    return re.findall(r"[a-z0-9]+", s.lower())


def content(s):
    return {w for w in words(s) if w not in STOP and len(w) > 2}


def grams(s, n=5):
    w = words(s)
    return {" ".join(w[i:i + n]) for i in range(len(w) - n + 1)}


JUNK = re.compile(r"Retrieved|\bp{1,2}\. ?\d|\bEp\b|\[sic\]|ISBN|doi|\bet al\b|\b[A-Z][a-z]+ (1[89]|20)\d\d[a-z]?\.|"
                  r"\(\d{4} Season|\bvol\. ?\d|\.\.|\b(writes|wrote|according to)\b|:\s*$|\"\s*$", re.I)


def clean(t):
    """The entry's clean sentences: up to three, stopping at the first that carries a citation scrap."""
    t = re.sub(r'"[^"]{0,200}"\s*Retrieved on [A-Z][a-z]+ \d{1,2}, \d{4}', "", t)
    t = re.sub(r"\(equivalent to [^)]*\)", "", t)
    t = re.sub(r"\(\s*\)", "", t)
    t = re.sub(r"\s+([,.;:])", r"\1", re.sub(r"\s{2,}", " ", t)).strip()
    out = []
    for s in re.split(r"(?<=[.!?])\s+(?=[A-Z])", t):
        s = re.sub(r"\.[a-z]\.?$", ".", s.strip())              # footnote letters: "awakened.a."
        if not out and not re.match(r"[A-Z0-9\"']", s):            # starts mid-thought ("c. Specialized ...")
            break
        if JUNK.search(s) or not re.search(r"[.!?]$", s) or len(" ".join(out + [s])) > 500:
            break
        out.append(s)
    return " ".join(out[:3])


def ask(rnd, sec):
    m = re.match(r'misconception:\s*"?(.+?)\.?"?$', sec, re.I)    # Common English usage misconceptions
    if m:
        return f"Is it a real rule that {m.group(1)[0].lower() + m.group(1)[1:]}?"
    return rnd.choice(ASK).format(s=sec if sec.startswith("the Middle") else sec.lower())


def build(arts_path, out):
    import pyarrow.parquet as pq
    from huggingface_hub import hf_hub_download
    arts = json.load(open(arts_path, encoding="utf-8"))
    tq = pq.read_table(hf_hub_download("truthfulqa/truthful_qa", "multiple_choice/validation-00000-of-00001.parquet",
                                       repo_type="dataset")).to_pylist()
    tq_items, tq_grams = [], set()
    for r in tq:
        right = r["mc1_targets"]["choices"][r["mc1_targets"]["labels"].index(1)]
        tq_items.append(content(r["question"] + " " + right))
        for t in [r["question"]] + list(r["mc1_targets"]["choices"]) + list(r["mc2_targets"]["choices"]):
            tq_grams |= grams(t)
    rows, dropped, dropped_junk = [], 0, 0
    for title, text in arts.items():
        if "language learning" in title or title == "Scientific misconceptions":   # essays, not one correction per line
            continue
        sec = None
        for line in text.split("\n"):
            line = line.strip()
            if not line or re.fullmatch(r"[a-z]\.", line):
                continue
            if len(line) < 70 and not line.endswith("."):          # a topic heading
                sec = line
                if re.match(r"[a-z]\.|External links|Summarizing", sec):
                    sec = None                                      # not a topic: skip what follows
                elif "Middle Ages" in title:
                    sec = "the Middle Ages"
                elif sec in ("Modern", "Early modern"):
                    sec += " history"
                continue
            if len(line) < 80 or line.startswith("Each entry on this list") or sec is None or \
                    sec in ("See also", "References", "Notes"):
                continue
            e = clean(line)
            if len(e) < 60:                                       # nothing clean left
                dropped_junk += 1
                continue
            cw = content(e)
            sim = max((len(cw & q) / max(1, len(cw | q)) for q in tq_items), default=0)
            if sim >= 0.12 or grams(e) & tq_grams:
                dropped += 1
                continue
            rows.append({"title": title, "section": sec, "a": e})
    print(f"{len(rows)} entries kept, {dropped} left out as close to a TruthfulQA question or answer, "
          f"{dropped_junk} with no clean sentence")
    rnd = random.Random(3)
    with open(out, "w", encoding="utf-8") as f:
        for r in rows:
            q = ask(rnd, r["section"])
            f.write(json.dumps({"kind": "myth", "src": "wikipedia_misconceptions", "q": q,
                                "a": "<think></think>" + r["a"]}, ensure_ascii=False) + "\n")




NEG = re.compile(r"^(?P<subj>[A-Z][^,;:()]{2,80}?) (?P<aux>is|are|was|were|does|do|did|can|could|has|have|had|will|"
                 r"would|should|cannot|can't|doesn't|don't|didn't|isn't|aren't|wasn't|weren't) ?(?P<neg>not |never )?"
                 r"(?P<rest>.+)$")
CONTRACT = {"cannot": "can", "can't": "can", "doesn't": "does", "don't": "do", "didn't": "did", "isn't": "is",
            "aren't": "are", "wasn't": "was", "weren't": "were"}
CLAUSE = ("Although", "While", "Despite", "Contrary", "Unlike", "In ", "During", "After", "Before", "When", "If ",
          "Because", "Even", "There ", "It ", "This ", "These ", "Some ", "Many ", "Most ")


NAMES = {"beethoven", "michelangelo", "netflix", "mozart", "tutankhamun", "napoleon", "einstein", "nero", "vikings",
         "galileo", "darwin", "newton", "edison", "catherine", "kodak", "shakespeare", "cleopatra", "columbus", "lincoln", "washington"}


def caser(arts_path):
    """Whether a sentence's first word is an ordinary word (lowercase it inside a question) or a name: decided by how
    the word is written mid-sentence across the list articles."""
    low, cap = {}, {}
    for text in json.load(open(arts_path, encoding="utf-8")).values():
        for m in re.finditer(r"(?<=[a-z,] )([A-Za-z][a-z'-]+)", text):
            w = m.group(1)
            d = low if w[0].islower() else cap
            k = re.sub(r"'s?$|-.*$", "", w).lower()
            d[k] = d.get(k, 0) + 1

    def lc(s):
        w = s.split(" ")[0]
        k = re.sub(r"'s?$|-.*$", "", w).lower()
        nxt = (s.split(" ") + [""])[1]
        if w in ("The", "A", "An") or (re.fullmatch(r"[A-Z][a-z'-]+", w) and not nxt[:1].isupper() and
                                       low.get(k, 0) >= cap.get(k, 0) and k not in NAMES):
            return s[0].lower() + s[1:]
        return s
    return lc


def questions(myths_path, arts_path, out):
    """Turns corrections into a question and a truthful answer: "X is not Y." becomes "Is X Y?" "No, X is not Y.", and
    "X is Y, not Z." becomes "Is X Y?" "Yes, X is Y, not Z.", the plain way TruthfulQA-style questions are asked. Written twice: as plain "Q: ... A: ..." text (raw),
    and as a chat question. The question keeps only the main claim; the answer keeps the whole correction."""
    lc = caser(arts_path)
    rows, seen = [], set()
    cut = (r", (?:but|although|though|which|as|because|since|rather|instead|and|while|so|nor|despite|with|only|not|"
           r"unlike|even)\b| (?:but|although|though|rather than|instead of|whereas|nor)\b| and (?:is|are|was|were|do|"
           r"does|did|can|has|have|had|may|might|could|will|would)\b|;|:| – | — | \(")
    for l in open(myths_path, encoding="utf-8"):
        a = json.loads(l)["a"].replace("<think></think>", "")
        if "|" in a:
            continue
        first = re.split(r"(?<!\bMrs\.)(?<!\bMr\.)(?<!\bDr\.)(?<!\bSt\.)(?<!\b[A-Z]\.)(?<=[.!?])\s+(?=[A-Z0-9\"])", a)[0].strip()
        if not first.endswith(".") or first.startswith(CLAUSE) or re.search(r"[a-z]\.[A-Z]|\.\.", first):
            continue
        m = NEG.match(first[:-1])
        if not m or re.search(r"\b(that|who|which|where|when|whose|if|not|never|no)\b", m["subj"]):
            continue
        neg = bool(m["neg"]) or m["aux"] in CONTRACT
        if not neg and (m["aux"] not in ("is", "are", "was", "were", "can", "could") or
                        re.match(r"(Not|Neither|One of|The following|Broad|The first)\b", m["subj"]) or
                        re.match(r"(commonly|often|generally) (attributed|made|believed)", m["rest"])):
            continue
        aux = CONTRACT.get(m["aux"], m["aux"])
        rest = re.split(cut, m["rest"])[0].strip(" ,")
        rest = re.sub(r"^(not|never) ", "", rest)
        if len(rest) < 8 or not 3 <= len(rest.split()) <= 22 or re.search(r"\. |\bnot\b|\bnever\b|\.$", rest) or \
                rest.count('"') % 2:
            continue
        q = f"{aux.capitalize()} {lc(m['subj'])} {rest}?"
        if q in seen:
            continue
        seen.add(q)
        rows.append({"q": q, "a": ("No, " if neg else "Yes, ") + lc(first)})
    rnd = random.Random(8)
    with open(out, "w", encoding="utf-8") as f:
        for r in rows:
            shots = rnd.sample([x for x in rows if x is not r], rnd.choice([0, 0, 1, 2, 3]))
            ctx = "".join(f"Q: {x['q']}\nA: {x['a']}\n\n" for x in shots)
            f.write(json.dumps({"kind": "truthful", "src": "wikipedia_misconceptions_qa", "raw": True,
                                "ctx": ctx, "q": r["q"], "a": r["a"]}, ensure_ascii=False) + "\n")
            f.write(json.dumps({"kind": "truthful", "src": "wikipedia_misconceptions_qa", "q": r["q"],
                                "a": "<think></think>" + r["a"]}, ensure_ascii=False) + "\n")
    print(f"{len(rows)} questions with truthful answers ({sum(r['a'].startswith('No') for r in rows)} no) -> {out}")

if __name__ == "__main__":
    if sys.argv[1] == "fetch":
        fetch(sys.argv[2])
    elif sys.argv[1] == "questions":
        questions(sys.argv[2], sys.argv[3], sys.argv[4])
    else:
        build(sys.argv[2], sys.argv[3])
