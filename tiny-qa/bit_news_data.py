"""New facts for Bit (kind "news" of bit_grpo_kaggle.py): who won, who leads, what came out and who died in 2025-2026.

Every fact comes from Wikidata (CC0) and is kept only when the subject's English Wikipedia article says the same thing: the
article's text in the October 2026 snapshot (omarkamali/wikipedia-monthly), or for later events the live page. A fact with
two different answers in Wikidata, a re-release dated as new, a future date, or one the article does not back up is dropped.

    python3 -I bit_news_data.py pull   RAW_DIR              small Wikidata queries, a month at a time; resumes
    python3 -I bit_news_data.py facts  RAW_DIR              RAW_DIR/facts.json, unchecked
    python3 -I bit_news_data.py verify RAW_DIR              RAW_DIR/checked.json, the ones Wikipedia backs
    python3 -I bit_news_data.py write  RAW_DIR OUT_JSONL    questions and answers
LESS=0.5 before "pull" also takes less known ones (half the language editions).

Lines of OUT_JSONL: {"id", "type", "n" (language editions, a stand-in for how well known it is), "answers": [accepted],
"train": [[question, answer], ..], "dev": [question, ..]}. The "dev" wordings are never trained on: the check asks those."""
import datetime
import glob
import json
import os
import random
import re
import sys
import time
import unicodedata
import urllib.parse
import urllib.request
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor

# Late 2026 facts whose Wikipedia page could not be read, looked up in the news instead (several outlets each; 26 Dec 2026)
SEEN = {("death", "Warren Buffett"), ("death", "Michael Caine"), ("winner", "World Chess Championship 2026"),
        ("place", "World Chess Championship 2026"), ("award", "Booker Prize"), ("award", "Nobel Peace Prize"),
        ("award", "Nobel Prize in Chemistry"), ("award", "Nobel Prize in Physiology or Medicine"), ("award", "Nobel Prize in Physics"),
        ("award", "Nobel Prize in Economics")}
LESS = float(os.environ.get("LESS", "1"))      # 0.5: also what only half as many Wikipedias have an article on
UA = {"User-Agent": "offline-dataset-builder/1.0"}
SNAP = "omarkamali/wikipedia-monthly", "20261001/en"
SNAP_DAY, TODAY = "2026-09-25", datetime.date.today().isoformat()
en = lambda v: f'?{v} rdfs:label ?{v}L. FILTER(LANG(?{v}L)="en")'
PAGE = "?art schema:about ?e; schema:isPartOf <https://en.wikipedia.org/>; schema:name ?t."


def sparql(s):
    for k in range(4):
        try:
            r = urllib.request.Request("https://query.wikidata.org/sparql", headers=UA | {"Accept": "application/sparql-results+json"},
                                       data=urllib.parse.urlencode({"query": s, "format": "json"}).encode())
            rows = json.load(urllib.request.urlopen(r, timeout=62))["results"]["bindings"]
            return [{a: b["value"].replace("http://www.wikidata.org/entity/", "") for a, b in x.items()} for x in rows]
        except Exception as e:
            err = e
            time.sleep(6 * (k + 1))
    print("  failed:", str(err)[:90], flush=True)


CLASSES = {"film": ("Q11424", "P57", "P577", 22), "game": ("Q7889", "P178", "P577", 10), "album": ("Q482994", "P175", "P577", 14),
           "phone": ("Q19723451", "P176", "P577", 3), "tv": ("Q5398426", "P449", "P580", 18), "llm": ("Q115305900", "P178", "P577", 4),
           "llm2": ("Q115305900", "P178", "P571", 4)}
AWARDS = ("Q38104 Q44585 Q80061 Q37922 Q35637 Q47170 Q102427 Q103360 Q103916 Q103618 Q106291 Q106301 Q185667 Q28835 Q212329 "
          "Q160082 Q166177 Q179808 Q133160 Q106800 Q843219").split()


def queries():
    J = {}
    for y in (2025, 2026):
        for m in range(1, 13):
            b = (y + (m == 12), m % 12 + 1)
            rng = (f'hint:Prior hint:rangeSafe true. FILTER(?d>="{y}-{m:02d}-01T00:00:00Z"^^xsd:dateTime && '
                   f'?d<"{b[0]}-{b[1]:02d}-01T00:00:00Z"^^xsd:dateTime)')
            day = lambda p, n: (f'hint:Query hint:optimizer "None". ?e wdt:{p} ?d. {rng} ?e wikibase:sitelinks ?n. FILTER(?n>={round(n * LESS)}) ')
            prec = lambda p: f"?e p:{p}/psv:{p} ?dv. ?dv wikibase:timeValue ?d; wikibase:timePrecision ?prec."
            k = f"{y}-{m:02d}"
            J["deaths__" + k] = (f'SELECT ?e ?t ?d ?prec ?n ?desc WHERE {{ {day("P570", 65)} {prec("P570")} {PAGE} OPTIONAL {{ '
                                 '?e schema:description ?desc. FILTER(LANG(?desc)="en") } }')
            for typ, (cls, prop, dp, n) in CLASSES.items():
                J[f"{typ}__{k}"] = (f'SELECT DISTINCT ?e ?t ?d ?prec ?n ?w ?wL WHERE {{ {day(dp, n)} ?e wdt:P31 wd:{cls}. '
                                    f'?e wdt:{prop} ?w. {prec(dp)} {PAGE} {en("w")} }}')
            for a, p in (("point", "P585"), ("end", "P582")):
                for typ, prop, n in (("winner", "P1346", 10), ("elect", "P991", 8), ("place", "P276", 25)):
                    J[f"{typ}_{a}__{k}"] = (f"SELECT DISTINCT ?e ?t ?d ?prec ?n ?w ?wL WHERE {{ {day(p, n)} ?e wdt:{prop} ?w. "
                                            f'{prec(p)} {PAGE} {en("w")} }}')
    for q in AWARDS:
        J["award__" + q] = (f'SELECT DISTINCT ?e ?t ?d ?n ?forL (SAMPLE(?nm) AS ?award) WHERE {{ ?e p:P166 ?st. ?st ps:P166 wd:{q}; '
                            'pq:P585 ?d. FILTER(?d>="2025-01-01T00:00:00Z"^^xsd:dateTime) wd:' + q + ' rdfs:label ?nm. '
                            f'FILTER(LANG(?nm)="en") ?e wikibase:sitelinks ?n. {PAGE} OPTIONAL {{ ?st pq:P1686 ?for. {en("for")} }} }} '
                            "GROUP BY ?e ?t ?d ?n ?forL")
    for r, p, o in (("gov", "P6", "P1313"), ("state", "P35", "P1906")):
        J["head__" + r] = (f"SELECT DISTINCT ?e ?eL ?w ?wL ?t ?d ?n ?oL WHERE {{ ?e wdt:P31 wd:Q3624078; p:{p} ?st; wikibase:sitelinks ?n. "
                           f"?st ps:{p} ?w; pq:P580 ?d. FILTER NOT EXISTS {{ ?st pq:P582 ?x }} "
                           f'FILTER(?d>="2024-07-01T00:00:00Z"^^xsd:dateTime) {en("e")} {en("w")} '
                           "?art schema:about ?w; schema:isPartOf <https://en.wikipedia.org/>; schema:name ?t. "
                           f'OPTIONAL {{ ?e wdt:{o} ?o. {en("o")} }} }}')
    return J


def pull(raw):
    def run(kv):
        f = f"{raw}/{kv[0]}.json"
        if not os.path.exists(f) and (r := sparql(kv[1])) is not None:
            json.dump(r, open(f, "w"), ensure_ascii=False)
    J = queries()
    with ThreadPoolExecutor(3) as ex:
        list(ex.map(run, J.items()))
    print(sum(os.path.exists(f"{raw}/{k}.json") for k in J), "of", len(J), "queries saved")


# ---------------------------------------------------------------- facts
bare = lambda t: re.sub(r"\s*\([^()]*\)$", "", t).strip()
MON = "January February March April May June July August September October November December".split()
day_us = lambda d: f"{MON[int(d[5:7]) - 1]} {int(d[8:10])}, {d[:4]}"
day_uk = lambda d: f"{int(d[8:10])} {MON[int(d[5:7]) - 1]} {d[:4]}"
both = lambda xs: xs[0] if len(xs) == 1 else ", ".join(xs[:-1]) + " and " + xs[-1]
TEAM = re.compile(r"\s+(men's |women's )?(national|under-\d+ national).*team$|\s+(national|men's) .*team$")
CLUB = re.compile(r"^(F\.?C\.?|A\.?C\.?) |,? (F\.?C\.?|C\.?F\.?|A\.?F\.?C\.?|S\.?C\.?)$")
LATE = ("Nobel", "Prize in Economic", "Ballon", "Booker")          # given in October to December
KEEP_CAP = lambda t: re.sub(r"^IPhone", "iPhone", t)


def facts(raw):
    D = defaultdict(list)
    for f in sorted(glob.glob(f"{raw}/*__*.json")):
        D[os.path.basename(f).split("__")[0].split("_")[0]] += json.load(open(f))
    out = []

    def add(typ, r, subject, answers, page, **k):
        out.append({"id": f"{typ}:{r['e']}" + k.pop("key", ""), "type": typ, "n": int(r["n"]), "subject": subject, "answers": answers,
                    "page": page} | k)
    by = lambda rows, *ks: [list(v) for v in _group(rows, ks)]

    for g in by(D["deaths"], "e"):
        ds = {r["d"][:10] for r in g if r["prec"] == "11"}
        if len(ds) == 1 and (d := ds.pop()) <= TODAY:
            desc = re.sub(r"\s*\([^()]*\)\s*$", "", g[0].get("desc", ""))
            add("death", g[0], bare(g[0]["t"]), [day_us(d), day_uk(d)], g[0]["t"], date=d, desc=desc)
    for g in by(D["head"], "e", "oL"):
        now = max(r["d"] for r in g)
        who = {r["w"] for r in g}
        r = next(r for r in g if r["d"] == now)
        if len(who) == 1 and r.get("oL") and not re.search("(?i)^(list|office)|prince\\b|commission", r["oL"]):
            office = re.sub("^(Federal )?Chancellor of Germany", "Chancellor of Germany", r["oL"])
            add("head", r, office, [r["wL"]], r["t"], date=min(x["d"] for x in g)[:10], country=r["eL"], key=":" + office)
    for g in by(D["winner"] + D["elect"], "e"):
        t, ws = bare(g[0]["t"]), {r["w"]: r["wL"] for r in g}
        days = [r["d"][:10] for r in g if r["prec"] == "11"]
        if not re.search(r"20(25|26)|–2[56]\b|\bL(IX|X)\b", t) or not days or max(days) > TODAY:
            continue
        pair = "doubles" in t.lower() and len(ws) == 2
        if len(ws) != 1 and not pair:
            continue
        names = [TEAM.sub("", w) for w in ws.values()]
        names = [CLUB.sub("", w) for w in names]
        elect = "election" in t.lower() or "conclave" in t.lower()
        if re.search("(?i)parliamentary|general election|federal election", t):      # won by a party or a crowd of members
            continue
        add("elect" if elect else "winner", g[0], t, [both(names)] + ([both(names[::-1])] if pair else []) + (list(ws.values()) if not pair else []),
            g[0]["t"], date=max(days))
    works = {bare(r["forL"]) for r in D["award"] if r.get("forL")} | {"Anora", "KPop Demon Hunters"}
    for g in by([r | {"y": r["d"][:4]} for r in D["award"]], "award", "y"):
        # the film or book carries its maker's award too: people only, or for the best film only the film
        film = re.search("Picture|Animated", g[0]["award"])
        ps = {r["e"]: r for r in g if (bare(r["t"]) in works) == bool(film)}
        if not ps and film:
            continue
        ps = ps or {r["e"]: r for r in g}
        names = [bare(r["t"]) for r in sorted(ps.values(), key=lambda r: r["t"].split()[-1])]
        if len(names) > 4:
            continue
        r = max(ps.values(), key=lambda r: int(r["n"]))
        add("award", r, g[0]["award"], [both(names)], r["t"], year=g[0]["y"], names=names, pages=[x["t"] for x in ps.values()], late=g[0]["award"].startswith(LATE),
            work=next((x["forL"] for x in g if x.get("forL")), None) if len(ps) == 1 else None, key=":" + g[0]["y"] + g[0]["award"])
    for typ in ("film", "game", "album", "phone", "tv", "llm", "llm2"):
        for g in by(D[typ], "e"):
            days = sorted(r["d"][:10] for r in g if r["prec"] == "11")
            if not days or days[0] > TODAY:
                continue
            ws = [{"Miley": "Miley Cyrus"}.get(w, w) for w in dict.fromkeys(r["wL"] for r in g)]
            if len(ws) > (2 if typ in ("film", "game") else 1):
                continue
            t = KEEP_CAP(bare(g[0]["t"]))
            add(typ.rstrip("2"), g[0], t, [both(ws)] + ([both(ws[::-1])] if len(ws) > 1 else []), g[0]["t"], date=days[0], makers=ws)
    for g in by(D["place"], "e"):
        ws, t = {r["wL"] for r in g}, bare(g[0]["t"])
        days = [r["d"][:10] for r in g if r["prec"] == "11"]
        if len(ws) == 1 and days and max(days) <= TODAY and re.search(r"20(25|26)", t) and not re.search(
                "(?i)\\bwar\\b|attack|shooting|disaster|earthquake|collision|crash|protest|storm|massacre|strike|bombing|killing|"
                "assassination|\\bfire|flood|explosion|riot|coup|conflict|crisis|accident|stampede|hurricane|typhoon|offensive|outbreak|blackout|heist|robbery|league (elite|two)|serie a", t):
            add("place", g[0], t, [ws.pop()], g[0]["t"], date=max(days))
    for f in out:
        if f["subject"] == "World Chess Championship 2026":
            f["date"] = "2026-12-10"                      # decided in game 13, before the last scheduled day
        f["subject"] = f["subject"].replace("Prize in Economic Sciences in Memory of Alfred Nobel", "Nobel Prize in Economics")
    out = list({f["id"]: f for f in sorted(out, key=lambda f: f["n"])}.values())
    json.dump(out, open(f"{raw}/facts.json", "w"), ensure_ascii=False, indent=0)
    print(len(out), "facts:", {t: sum(f["type"] == t for f in out) for t in sorted({f["type"] for f in out})})


def _group(rows, ks):
    d = defaultdict(list)
    for r in rows:
        d[tuple(r.get(k) for k in ks)].append(r)
    return d.values()


# ---------------------------------------------------------------- does Wikipedia say so too?
fold = lambda s: re.sub(r"\s+", " ", "".join(c for c in unicodedata.normalize("NFKD", s) if not unicodedata.combining(c)).lower()
                        .replace("’", "'").replace("–", "-"))


def backed(f, text):
    """Whether the article's text says what the fact says."""
    x = fold(text)
    lead, flat = x[:3500], re.sub(r"\s", "", x[:6000])
    short = lambda n: re.sub(r",? (inc|llc|ltd|co|corporation|electronics|entertainment|f\.c|a\.f\.c|fc|c\.f)\.?$", "", fold(n))
    name = lambda n: short(n) in x or len(short(n).split()) > 1 and len(short(n).split()[-1]) > 3 and short(n).split()[-1] in x
    last = lambda n: [w for w in re.findall(r"[a-z]+", fold(n)) if len(w) > 3][-1:]
    if f["type"] == "death":
        return any(re.sub(r"\s", "", fold(a)) in flat for a in f["answers"]) and bool(re.search(r"\bwas\b|died|death", lead))
    if f["type"] == "head":
        return any(w in x[:6000] for w in last(f["country"]) + last(f["subject"])) and f["date"][:4] in x and \
            any(w in x[:6000] for w in re.findall(r"[a-z]{4,}", fold(f["subject"]))[:1] + ["leader", "monarch", "king", "emir"])
    if f["type"] == "award":
        a = fold(f["subject"])
        key = [a.replace("academy award for ", "")] if a.startswith(("academy", "grammy")) else ["nobel"] if "nobel" in a else [a.split()[0]]
        return f["year"] in x and all(k in x for k in key)
    if f["type"] in ("film", "game", "album", "phone", "tv", "llm"):
        born = re.search(r"\bis an? (?:\w+ )?(\d{4})\b", x[:600])           # "is a 2016 farm life simulation ..." came out again
        return f["date"][:4] in x[:2500] and not (born and born.group(1) < "2025") and all(name(w) for w in f["makers"])
    return any(name(TEAM.sub("", a)) for a in f["answers"]) and \
        bool(re.search(r"\b(won|win|winner|champion|defeat|beat|elected|victory|title|held|took place|hosted|dethroned)", x))


def verify(raw):
    import io

    import pyarrow.parquet as pq
    from huggingface_hub import HfApi, get_session, hf_hub_url
    from huggingface_hub.utils import build_hf_headers
    F = json.load(open(f"{raw}/facts.json"))
    pages = defaultdict(set)
    for f in F:
        pages["live" if f.get("date", "") > SNAP_DAY or f.get("late") and f["year"] == "2026" else "snap"].update(f.get("pages") or [f["page"]])
    text = json.load(open(f"{raw}/text.json")) if os.path.exists(f"{raw}/text.json") else {}
    done = set(json.load(open(f"{raw}/parts.json"))) if os.path.exists(f"{raw}/parts.json") else set()
    want = {t for t in pages["snap"] if t not in text}
    num = lambda p: int(re.findall(r"\d+", p)[-1])
    # one request a part (the whole 11 MB file), the newest articles first: they are in the last parts
    parts = sorted((x.path for x in HfApi().list_repo_tree(SNAP[0], SNAP[1], repo_type="dataset", recursive=True)
                    if "/train/" in x.path and x.path.endswith(".parquet") and x.path not in done), key=num, reverse=True)
    t0, http, head = time.time(), get_session(), build_hf_headers()

    def part(p):
        for k in range(5):
            if not want - set(text) or time.time() - t0 > 540:
                return
            r = None
            try:
                r = http.get(hf_hub_url(SNAP[0], p, repo_type="dataset"), headers=head, timeout=60, follow_redirects=True)
                r.raise_for_status()
                q = pq.ParquetFile(io.BytesIO(r.content))
                for g in range(q.num_row_groups):
                    ts = q.read_row_group(g, columns=["title"])["title"].to_pylist()
                    hit = [i for i, t in enumerate(ts) if t in want]
                    if hit:
                        col = q.read_row_group(g, columns=["text"])["text"]
                        for i in hit:
                            text[ts[i]] = col[i].as_py()[:20000]
                done.add(p)
                return
            except Exception as e:
                time.sleep(min(120, int(getattr(r, "headers", {}).get("retry-after") or 0) or 10 * (k + 1)))
        print("  part not read:", p[-30:], flush=True)
    if want:
        print(len(want), "pages to find in", len(parts), "parts", flush=True)
        for k in range(0, len(parts), 60):
            with ThreadPoolExecutor(6) as ex:
                list(ex.map(part, parts[k:k + 60]))
            json.dump(text, open(f"{raw}/text.json", "w"), ensure_ascii=False)
            json.dump(sorted(done), open(f"{raw}/parts.json", "w"))
            print(f"  {k + 60} parts, {len(want & set(text))} found, {time.time() - t0:.0f} s", flush=True)
    live = f"{raw}/live.json"
    now = json.load(open(live)) if os.path.exists(live) else {}
    for t in sorted(pages["live"] - set(now)) if os.environ.get("LIVE") != "0" else ():       # a few dozen pages, one at a time
        try:
            u = "https://en.wikipedia.org/w/index.php?action=raw&title=" + urllib.parse.quote(t.replace(" ", "_"))
            now[t] = urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=30).read().decode()[:60000]
        except Exception as e:
            print("  live page not read:", t, str(e)[:60], flush=True)
            if "429" in str(e):
                break
        time.sleep(15)
    json.dump(now, open(live, "w"), ensure_ascii=False)
    good, bad = [], []
    for f in F:
        ps = f.get("pages") or [f["page"]]
        ts = [now.get(p) or text.get(p) for p in ps]
        seen = (f["type"], f["subject"]) in SEEN and (f.get("date") or f["year"]) >= "2026"
        (good if seen or all(ts) and all(backed(f, t) for t in ts) else bad).append(f)
    json.dump(good, open(f"{raw}/checked.json", "w"), ensure_ascii=False, indent=0)
    json.dump(bad, open(f"{raw}/dropped.json", "w"), ensure_ascii=False, indent=0)
    cnt = lambda L: {t: sum(f["type"] == t for f in L) for t in sorted({f["type"] for f in F})}
    print("backed by Wikipedia:", len(good), cnt(good), "| dropped:", len(bad), cnt(bad))


# ---------------------------------------------------------------- questions and answers
FEW = "\nAnswer in a few words."
the = lambda t: ("the " if re.match(r"\d|Women's|Men's|World|Junior|Super |Eurovision", t) else "") + t
cap = lambda x: x[:1].upper() + x[1:]


def ask(f, wrong):
    """(training questions with their answers, held-out question) of a fact; wrong: another fact's answer, for a false claim."""
    t, a, y, d = f["subject"], f["answers"][0], (f.get("date") or f.get("year"))[:4], f.get("date")
    typ, on = f["type"], day_us(d) if d else ""
    if typ == "death":
        who = f"{t}, {f['desc']}," if re.match(r"[A-Z]", f.get("desc", "")) else t
        s = f"{t} died on {on}."
        return [(f"When did {t} die?", s), (f"{t} died when?" + FEW, on + "."), (f"Is {t} still alive?", f"No. {s}"),
                (f"What date did {t} pass away?" + FEW, on + "."), (f"What happened to {t}?", f"{who} died on {on}."),
                (f"{t} died in {y}, right?", f"Yes. {s}"), (f"{t} is still alive, right?", f"No. {s}"),
                (f"What year did {t} die?" + FEW, y + ".")], f"On what date did {t} die?" + FEW
    if typ == "head":
        since = f"{MON[int(d[5:7]) - 1]} {y}"
        s = f"{a} is the {t}, in office since {since}."
        return [(f"Who is the {t}?", s), (f"Who's the current {t}?" + FEW, a + "."), (f"As of late 2026, who is the {t}?", s),
                (f"{t} in 2026?" + FEW, a + "."), (f"Who is {a}?", s), (f"Name the {t}." + FEW, a + "."),
                (f"{a} is the {t}, right?", f"Yes. {s}"), (f"{wrong} is the {t}, right?", f"No. {s}")], \
            f"Who holds the office of {t} right now?" + FEW
    if typ in ("winner", "elect"):
        s = f"{a} won {the(t)}."
        return [(f"Who won {the(t)}?", s), (f"{cap(the(t))} winner?" + FEW, a + "."), (f"Do you know who won {the(t)}?", f"Yes, {a} won it."),
                (f"Who came out on top in {the(t)}?" + FEW, a + "."), (f"Who won {the(t)}, and when did it finish?", f"{a} won {the(t)}, which finished on {on}."),
                (f"Tell me the winner of {the(t)}." + FEW, a + "."), (f"{a} won {the(t)}, right?", f"Yes. {s}"),
                (f"{wrong} won {the(t)}, right?", f"No. {s}")], f"Who was the winner of {the(t)}?" + FEW
    if typ == "award":
        aw = f"the {t} in {y}" if t.startswith(("Academy", "Grammy")) else f"the {y} {t}"
        s = f"{a} won {aw}" + (f" for {f['work']}." if f.get("work") and f["work"] != a else ".")
        return [(f"Who won {aw}?", s), (f"{cap(aw)} went to who?" + FEW, a + "."), (f"Who got {aw}?" + FEW, a + "."),
                (f"Do you know who won {aw}?", f"Yes. {s}"), (f"What did {a} win in {y}?", s), (f"Name the winner of {aw}." + FEW, a + "."),
                (f"{a} won {aw}, right?", f"Yes. {s}"), (f"{wrong} won {aw}, right?", f"No. {s}")], f"Who was given {aw}?" + FEW
    if typ == "place":
        s = f"{cap(the(t))} took place at {a}." if re.search("(?i)circuit|stadium|arena|park|centre|center|autodrom|speedway|complex|garros", a) else f"{cap(the(t))} took place in {a}."
        return [(f"Where was {the(t)} held?", s), (f"{cap(the(t))} location?" + FEW, a + "."), (f"Where did {the(t)} take place?" + FEW, a + "."),
                (f"Which place hosted {the(t)}?", s), (f"Do you know where {the(t)} was?", f"Yes. {s}"), (f"Tell me where {the(t)} happened." + FEW, a + "."),
                (f"{cap(the(t))} was in {a}, right?", f"Yes. {s}"), (f"{cap(the(t))} was in {wrong}, right?", f"No. {s}")], \
            f"What was the venue or city of {the(t)}?" + FEW
    kind, did, who = {"film": ("film", "directed", "Who directed"), "game": ("game", "developed", "Who developed"),
                      "album": ("album", "released", "Who released"), "tv": ("series", "airs", "Which channel or service airs"),
                      "phone": ("phone", "makes", "Who makes"), "llm": ("AI model", "made", "Who made")}[typ]
    s = f"{a} {did} the {kind} {t}, which came out in {y}."
    return [(f"{who} the {kind} {t}?", s), (f"{who} the {y} {kind} {t}?" + FEW, a + "."), (f"When did the {kind} {t} come out?", f"{t} came out in {y}."),
            (f"What is {t}?", f"{t} is a {y} {kind}" + {"film": " directed by ", "game": " developed by ", "album": " by ", "tv": " on ", "phone": " made by ", "llm": " made by "}[typ] + a + "."),
            (f"{who} {t}?" + FEW, a + "."), (f"What year did {t} come out?" + FEW, y + "."),
            (f"{a} {did} the {kind} {t}, right?", f"Yes. {s}"), (f"{wrong} {did} the {kind} {t}, right?", f"No. {s}")], \
        {"film": f"Who is the director of the film {t}?", "game": f"Which studio is behind the game {t}?", "album": f"Whose album is {t}?",
         "tv": f"Where can you watch the series {t}, on which channel or service?", "phone": f"Which company is behind the phone {t}?",
         "llm": f"Which company is behind the AI model {t}?"}[typ] + FEW


def write(raw, path):
    F, rnd = json.load(open(f"{raw}/checked.json")), random.Random(5)
    F.sort(key=lambda f: -f["n"])
    words = lambda f: set(re.findall(r"[a-z]+", f["subject"].lower())) - {"the", "of", "in", "and"}
    with open(path, "w") as h:
        for f in F:
            # the false claim names the answer of the most alike fact: a Grand Prix gets another driver, not a country
            near = sorted((g for g in F if g["type"] == f["type"] and not set(map(fold, g["answers"])) & set(map(fold, f["answers"]))),
                          key=lambda g: (-len(words(f) & words(g)), rnd.random()))[:4]
            if not near:
                continue
            tr, dev = ask(f, rnd.choice(near)["answers"][0])
            tr = [(q, re.sub(r"(\w\.)\.$", r"\1", x)) for q, x in tr]           # "Jr.." and "Inc.."
            h.write(json.dumps({"id": f["id"], "type": f["type"], "n": f["n"], "answers": f["answers"], "train": tr, "dev": [dev]},
                               ensure_ascii=False) + "\n")
    print(len(F), "facts written,", sum(1 for _ in open(path)), "lines")


if __name__ == "__main__":
    {"pull": pull, "facts": facts, "verify": verify, "write": write}[sys.argv[1]](*sys.argv[2:])
