"""Up-to-date knowledge for Bit: question-and-answer examples from English Wikipedia articles created in 2025-2026
(the newest parts of the October 2026 snapshot in omarkamali/wikipedia-monthly, ordered by page id), answered with
the article's own opening paragraph, so every answer is Wikipedia's text and nothing is made up.

Kept: articles whose opening mentions 2025 or 2026, with an opening of at least FRESH_MIN characters; left out: draws
and results pages ("- Singles", "- Doubles", "qualifying"), lists, disambiguation pages and species stubs. The longest
articles (a rough stand-in for notability) come first.

    python3 bit_fresh_data.py OUT_JSONL

    FRESH_PARTS  how many of the newest parts to read (65, about Jan 2025 to Sep 2026)
    FRESH_N      examples written (2500)          FRESH_MIN  shortest opening kept (300 characters)
"""
import json
import os
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor

SNAP = "datasets/omarkamali/wikipedia-monthly/20261001/en/train"
SKIP_TITLE = re.compile(r"(singles|doubles|qualifying|list of|discography|filmography|bibliography|season|squads?|"
                        r"results|electoral|by-election|\(disambiguation\)|– men's|– women's|– mixed)", re.I)
SKIP_LEAD = re.compile(r"\b(is a species of|is a genus of|may refer to|is a list of)\b")


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def lead(text, mn):
    """The article's opening: its first paragraphs up to about 700 characters, cut at a sentence end."""
    paras = [p.strip() for p in text.split("\n") if p.strip()]
    out = ""
    for p in paras:
        if p.startswith(("#", "|", "{", "*", "Category:")) or len(p) < 40:
            if out:
                break
            continue
        out = (out + "\n\n" + p).strip()
        if len(out) >= 450:
            break
    out = re.sub(r"\s*\([^()]*(pronounced|listen|IPA|;)[^()]*\)", "", out)     # pronunciation brackets
    out = re.sub(r"\[\d+\]|\[citation needed\]", "", out).replace("\\", "")
    out = re.sub(r"\(\s*[,;]?\s*\)", "", out)                     # brackets emptied of foreign-script names
    out = re.sub(r"\(\s*[,;]\s*", "(", out)
    out = re.sub(r"\s+([,.;:])", r"\1", re.sub(r"[ \t]+", " ", out)).strip()
    if len(out) > 750:
        cut = out[:750]
        out = cut[:max(cut.rfind(". "), cut.rfind(".\n")) + 1] or cut
    return out if len(out) >= mn else ""


def question(title, text):
    first = text.split(". ")[0]
    if re.search(r"\(born\b|\bborn \d", first[:200]):
        return f"Who is {title}?"
    if re.match(r"^(19|20)\d\d ", title):
        return f"Tell me about the {title}."
    return f"Tell me about {title}."


def part(n, mn):
    import pyarrow.parquet as pq
    from huggingface_hub import HfFileSystem
    fs = HfFileSystem(token=os.environ.get("HF_TOKEN", "proxy-injected"))
    for attempt in range(3):
        try:
            with fs.open(f"{SNAP}/train_part_{n:03d}.parquet", "rb") as f:
                rows = pq.ParquetFile(f).read(columns=["title", "text"]).to_pylist()
            break
        except Exception as e:                       # a dropped connection: try again
            log(f"part {n}: {type(e).__name__}, retrying")
            time.sleep(5)
    else:
        return []
    out = []
    for r in rows:
        t, x = r["title"], r["text"] or ""
        if SKIP_TITLE.search(t):
            continue
        ld = lead(x, mn)
        if not ld or SKIP_LEAD.search(ld) or not re.search(r"\b202[56]\b", ld):
            continue
        out.append({"title": t, "len": len(x), "q": question(t, ld), "a": ld})
    return out


def build(path):
    k, n, mn = int(os.environ.get("FRESH_PARTS", "65")), int(os.environ.get("FRESH_N", "2500")), \
        int(os.environ.get("FRESH_MIN", "300"))
    parts = list(range(1449, 1449 - k, -1))
    rows = []
    with ThreadPoolExecutor(6) as ex:
        for i, got in enumerate(ex.map(lambda p: part(p, mn), parts)):
            rows += got
            if i % 10 == 9:
                log(f"{i + 1}/{len(parts)} parts read, {len(rows)} articles kept")
    seen, keep = set(), []
    for r in sorted(rows, key=lambda r: -r["len"]):
        key = re.sub(r"\W+", " ", r["title"].lower()).strip()
        if key in seen:
            continue
        seen.add(key)
        keep.append({"kind": "fresh", "src": "wikipedia-2026-10", "title": r["title"], "q": r["q"], "a": r["a"]})
    keep = keep[:n]
    with open(path, "w", encoding="utf-8") as f:
        for r in keep:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    log(f"{len(keep)} up-to-date examples (of {len(rows)} articles that qualified) -> {path}")


if __name__ == "__main__":
    build(sys.argv[1])
