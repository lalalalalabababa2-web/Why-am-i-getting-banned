"""Reading practice for Bit's RL (kind "read" of bit_grpo_kaggle.py): questions to answer from numbered web results, laid
out exactly as the app's web search lays them out (WebSearch.kt), with [1]-style citations.

From the TRAINING splits of HotpotQA (distractor) and SQuAD 2.0, both CC BY-SA 4.0:
  hotpot  the question's two supporting paragraphs plus one or two of its distractors, shuffled; the answer must be
          given and the results that support it cited. Two in five of them come with distractors only: the results do
          not answer it, and the right reply says so instead of making something up
  squad   an answerable question's paragraph among one or two other paragraphs of the same article (its unanswerable ones
          are left out: many just turn a true sentence around, and correcting them is a fine answer too)

    python3 -I bit_read_data.py HOTPOT_PARQUET SQUAD_PARQUET OUT_JSONL [N]

Lines: {"q": the whole prompt, "ask": the question, "answers": [..] ([] when the results do not say), "cite": [numbers]}"""
import json
import random
import re
import sys

import pyarrow.parquet as pq

TAIL = ("\n\nUsing these web results, answer the message below in your own words, the way you would reply without them: "
        "the answer itself first, then the details that matter in a few short sentences or bullet points, with no headings "
        "or labels. If it is just a name or a topic, explain what it is. Do not copy or list the results; put [1]-style "
        "citations after the facts they support. They are from today and newer than your training: where they differ from "
        "what you remember, they are right. Give only links that appear in them, and if they do not cover it, say so in a "
        "few words.\n\n")
SITES = ["en.wikipedia.org", "britannica.com", "infoplease.com", "newworldencyclopedia.org", "encyclopedia.com"]
MONTHS = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split()
FULL = "January February March April May June July August September October November December".split()
clean = lambda x: re.sub(r"\s+", " ", re.sub(r"\[\d+\]", "", x)).strip()


def forms(ans):
    """A date is right written either way round."""
    if m := re.fullmatch(rf"(\d{{1,2}}) ({'|'.join(FULL)}),? (\d{{4}})", ans):
        return [ans, f"{m[2]} {m[1]}, {m[3]}"]
    if m := re.fullmatch(rf"({'|'.join(FULL)}) (\d{{1,2}}),? (\d{{4}})", ans):
        return [ans, f"{m[2]} {m[1]} {m[3]}"]
    return [ans]


def prompt(rnd, passages, question):
    date = f"{rnd.choice(MONTHS)} {rnd.randint(1, 28)}, {rnd.choice((2026, 2027))}"
    sites = rnd.sample(SITES, len(passages))
    return (f"Web results (searched today, {date}):" +
            "".join(f"\n[{i + 1}] {s}: {p}" for i, (s, p) in enumerate(zip(sites, passages))) + TAIL + question)


def hotpot(path, n, rnd):
    rows, out = pq.read_table(path).to_pylist(), []
    rnd.shuffle(rows)
    for r in rows:
        if len(out) >= n:
            break
        ans, need = clean(r["answer"]), set(r["supporting_facts"]["title"])
        text = {t: clean("".join(s)) for t, s in zip(r["context"]["title"], r["context"]["sentences"])}
        if r["level"] == "easy" or ans.lower() in ("yes", "no") or not 1 <= len(ans.split()) <= 6 or len(need) != 2 or \
                not need <= set(text) or any(not 80 <= len(text[t]) <= 900 for t in need):
            continue
        near = " ".join(text[t] for t in need).lower()
        if ans.lower() not in near:
            continue
        # a distractor that also holds the answer would make its citation right too: left out
        rest = [t for t in text if t not in need and 80 <= len(text[t]) <= 700 and ans.lower() not in text[t].lower()]
        if not rest:
            continue
        no = len(out) % 5 < 2 and len(rest) >= 2
        use = rnd.sample(rest, min(len(rest), 3)) if no else list(need) + rnd.sample(rest, min(len(rest), rnd.randint(1, 2)))
        rnd.shuffle(use)
        out.append({"q": prompt(rnd, [text[t] for t in use], clean(r["question"])), "ask": clean(r["question"]),
                    "answers": [] if no else forms(ans), "cite": [] if no else sorted(use.index(t) + 1 for t in need), "src": "hotpot"})
    return out


def squad(path, n, rnd):
    rows = pq.read_table(path).to_pylist()
    by = {}
    for r in rows:
        by.setdefault(r["title"], []).append(r["context"])
    by = {t: list(dict.fromkeys(c)) for t, c in by.items()}
    rnd.shuffle(rows)
    out = []
    for r in rows:
        if len(out) >= n:
            break
        ans = list(dict.fromkeys(clean(a) for a in r["answers"]["text"]))
        c, q = r["context"], clean(r["question"])
        if not 200 <= len(c) <= 900 or not ans or len(q.split()) < 6 or not q.endswith("?") or any(len(a.split()) > 6 for a in ans):
            continue
        rest = [x for x in by[r["title"]] if x != c and 150 <= len(x) <= 700 and not any(a.lower() in x.lower() for a in ans)]
        if not rest:
            continue
        use = [c] + rnd.sample(rest, min(len(rest), rnd.randint(1, 2)))
        rnd.shuffle(use)
        # SQuAD's questions lean on the article they came from ("When did she ..."): the title says which one
        ask = f"{r['title'].replace('_', ' ')}: {q}"
        out.append({"q": prompt(rnd, [clean(x) for x in use], ask), "ask": ask,
                    "answers": list(dict.fromkeys(x for a in ans for x in forms(a))), "cite": [use.index(c) + 1], "src": "squad"})
    return out


if __name__ == "__main__":
    rnd, n = random.Random(11), int(sys.argv[4]) if len(sys.argv) > 4 else 2400
    rows = hotpot(sys.argv[1], n // 2, rnd) + squad(sys.argv[2], n - n // 2, rnd)
    rnd.shuffle(rows)
    with open(sys.argv[3], "w") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    L = sorted(len(r["q"]) for r in rows)
    print(len(rows), "rows,", sum(not r["answers"] for r in rows), "with no answer in the results; prompt characters median",
          L[len(L) // 2], "longest", L[-1])
