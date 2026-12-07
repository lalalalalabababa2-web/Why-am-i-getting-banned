"""Recent events for Bit: question-and-answer examples from English Wikipedia articles about 2025 and 2026 events
("2026 FIFA World Cup", "2025 papal conclave", ...), answered with the article's own opening paragraph as it reads in
the October 2026 snapshot (omarkamali/wikipedia-monthly), so every answer is Wikipedia's text.

bit_fresh_data.py only reads the newest parts of the snapshot (articles created in 2025-2026). Articles about those
events are often older (the World Cup's was created years before it was played) but were rewritten once it happened,
so this script reads the titles of the whole snapshot first, then the text of the ones it keeps.

Kept: titles starting with 2025 or 2026 (not seasons, results pages, lists or "2025 in ..." pages) whose opening
mentions 2025 or 2026; the longest articles first. Titles already in FRESH (a bit_fresh_data.py output) are skipped.

    python3 bit_events_data.py OUT_JSONL

    EVENTS_N  examples written (1000)      EVENTS_PARTS  parts read (1450: all of them)
    FRESH     bit_fresh_data.py output whose titles are left out (optional)
"""
import json
import os
import random
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bit_fresh_data import SNAP, SKIP_LEAD, SKIP_TITLE, lead, log  # noqa: E402

TITLE = re.compile(r"^(2025|2026) (?!in )")
SKIP = re.compile(r"(–|-)\d\d\b|\b(season|team|squad|roster|draft|schedule|standings|statistics|timeline|calendar|"
                  r"nominations|nominees|candidates|qualification|qualifiers|round|stage|group [a-l]\b|leg\b|"
                  r"riders|entrants|participants|competitors|deaths|births|events)", re.I)
ASK = ["Tell me about the {t}.", "What do you know about the {t}?", "Give me a summary of the {t}.",
       "What happened in the {t}?"]


def fs():
    from huggingface_hub import HfFileSystem
    return HfFileSystem(token=os.environ.get("HF_TOKEN", "proxy-injected"))


def retry(fn, what):
    for attempt in range(4):
        try:
            return fn()
        except Exception as e:                       # a dropped connection: try again
            log(f"{what}: {type(e).__name__}, retrying")
            time.sleep(5 * (attempt + 1))
    return None


def titles(n):
    """(row group, title) of the matching titles in part n."""
    import pyarrow.parquet as pq

    def go():
        with fs().open(f"{SNAP}/train_part_{n:03d}.parquet", "rb") as f:
            pf = pq.ParquetFile(f)
            out, row = [], 0
            for g in range(pf.metadata.num_row_groups):
                for t in pf.read_row_group(g, columns=["title"]).column(0).to_pylist():
                    if TITLE.match(t) and not SKIP_TITLE.search(t) and not SKIP.search(t):
                        out.append((g, t))
                    row += 1
            return out
    return retry(go, f"part {n} titles") or []


def texts(n, groups, want):
    import pyarrow.parquet as pq

    def go():
        out = []
        with fs().open(f"{SNAP}/train_part_{n:03d}.parquet", "rb") as f:
            pf = pq.ParquetFile(f)
            for g in groups:
                for r in pf.read_row_group(g, columns=["title", "text"]).to_pylist():
                    if r["title"] in want:
                        out.append(r)
        return out
    return retry(go, f"part {n} text") or []


def build(path):
    k = int(os.environ.get("EVENTS_PARTS", "1450"))
    found = {}
    with ThreadPoolExecutor(12) as ex:
        for i, (n, got) in enumerate(zip(range(k), ex.map(titles, range(k)))):
            for g, t in got:
                found.setdefault(n, {}).setdefault(g, set()).add(t)
            if i % 100 == 99:
                log(f"{i + 1}/{k} parts' titles read, {sum(len(s) for d in found.values() for s in d.values())} match")
    skip = set()
    if os.environ.get("FRESH"):
        skip = {json.loads(l)["title"] for l in open(os.environ["FRESH"], encoding="utf-8")}
    rows = []
    jobs = [(n, sorted(d), set().union(*d.values()) - skip) for n, d in found.items()]
    with ThreadPoolExecutor(12) as ex:
        for i, got in enumerate(ex.map(lambda j: texts(*j), jobs)):
            for r in got:
                ld = lead(r["text"] or "", 300)
                if ld and not SKIP_LEAD.search(ld) and re.search(r"\b202[56]\b", ld):
                    rows.append({"title": r["title"], "len": len(r["text"]), "a": ld})
            if i % 100 == 99:
                log(f"{i + 1}/{len(jobs)} parts' text read, {len(rows)} articles kept")
    rnd = random.Random(5)
    keep = []
    for r in sorted(rows, key=lambda r: -r["len"])[:int(os.environ.get("EVENTS_N", "1000"))]:
        keep.append({"kind": "fresh", "src": "wikipedia-2026-10-events", "title": r["title"],
                     "q": rnd.choice(ASK).format(t=r["title"]), "a": r["a"]})
    with open(path, "w", encoding="utf-8") as f:
        for r in keep:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    log(f"{len(keep)} recent-event examples (of {len(rows)} articles that qualified) -> {path}")


if __name__ == "__main__":
    build(sys.argv[1])
