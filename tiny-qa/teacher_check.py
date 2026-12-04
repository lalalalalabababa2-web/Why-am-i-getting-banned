"""Checks the teacher's Wikipedia answers against the articles they are about, and writes teacher_fix.json.

The teacher answered "Tell me about X." from memory. For well-known topics that is fine; for obscure ones it often made
things up (wrong country, wrong job, invented dates). Each answer's checkable claims (numbers, names) are looked up in
the article's text. Answers where fewer than 60% are found are dropped; the worst ones (30% or less) become examples of
saying "I don't have reliable information about X" instead of guessing.

    python3 teacher_check.py teacher.jsonl simple_wiki.parquet es_wiki_shard.parquet teacher_fix.json
"""
import json, re, sys, unicodedata
import pyarrow.parquet as pq

FORMS = [r"Tell me about (.+)\.", r"What is (.+)\?", r"Explain (.+) in simple words\.", r"What should I know about (.+)\?",
         r"Háblame de (.+)\.", r"¿Qué es (.+)\?", r"Explícame (.+) con palabras sencillas\.", r"¿Qué sabes de (.+)\?"]
STOP = set("The A An In It Its This These That Those He She They His Her Their Some Many Most Also However Although "
           "While When Because As For El La Los Las Un Una Es Este Esta Estos Estas Su Sus Se En Por Para Como Aunque "
           "Además También Durante Fue Hoy Today Known Si Sin Con De Del Al Lo Le Les Y O Pero Mientras Cuando".split())


def title_of(q):
    for f in FORMS:
        m = re.fullmatch(f, q)
        if m:
            return m.group(1)


def norm(s):
    return unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()


def claims(a, title):
    """Numbers and capitalised names in the answer, minus the words of the title itself."""
    tw, out = set(norm(title).split()), set()
    for n in re.findall(r"\b\d[\d,.]*\b", a):
        n = n.rstrip(".,").replace(",", "")
        if len(n) >= 2:
            out.add(n)
    for m in re.finditer(r"(?<![.!?]\s)(?<!^)\b([A-ZÁÉÍÓÚÑ][\wáéíóúñü'-]+(?:\s+(?:de |del |of |the )?"
                         r"[A-ZÁÉÍÓÚÑ][\wáéíóúñü'-]+)*)", a):
        for p in m.group(1).split():
            if p not in STOP and p.lower() not in ("de", "del", "of", "the") and norm(p) not in tw and len(p) > 2:
                out.add(p)
    return out


def main(teacher, en_wiki, es_wiki, out):
    rows = [json.loads(l) for l in open(teacher, encoding="utf-8")]
    need = {"en": set(), "es": set()}
    for r in rows:
        if r["kind"].startswith("wiki"):
            need[r["kind"][-2:]].add(title_of(r["q"]))
    text = {}
    for lang, p in (("en", en_wiki), ("es", es_wiki)):
        for b in pq.ParquetFile(p).iter_batches(batch_size=4000, columns=["title", "text"]):
            for t, x in zip(b.column(0).to_pylist(), b.column(1).to_pylist()):
                if t in need[lang]:
                    text[(lang, t)] = norm(x)
    drop, unsure, n = [], [], 0
    for r in rows:
        if not r["kind"].startswith("wiki"):
            continue
        n += 1
        lang, t = r["kind"][-2:], title_of(r["q"])
        x = text.get((lang, t))
        c = claims(r["a"], t)
        if x is None or not c:
            continue
        s = sum(norm(w) in x for w in c) / len(c)
        if (len(c) >= 2 and s < 0.6) or s == 0:
            drop.append(r["q"])
            if s <= 0.3 and len(c) >= 3:
                unsure.append([r["q"], lang, t])
    json.dump({"drop": drop, "unsure": unsure}, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print(f"wiki answers {n:,}: dropped {len(drop):,}, of which {len(unsure):,} become 'not sure' examples")


if __name__ == "__main__":
    main(*sys.argv[1:5])
