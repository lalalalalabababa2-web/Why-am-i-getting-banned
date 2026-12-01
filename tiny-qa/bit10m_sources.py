#!/usr/bin/env python3
"""
Downloads and prepares the sources bit10m.py builds its questions from, into one folder.

    python3 bit10m_sources.py --src DIR [--wiki]

    es_dict.json         first definition and English translations of the 40,000 most common Spanish
                         words, filtered while streaming kaikki.org's Spanish Wiktionary extract (1.4 GB)
    muse_en_es.txt       MUSE English-Spanish dictionary
    nltk/corpora/wordnet Princeton WordNet 3.0 (from nltk_data on GitHub)
    wiki/...             with --wiki: Simple English Wikipedia and the first Spanish Wikipedia shard
                         (Hugging Face wikimedia/wikipedia, 20231101), for `bit10m.py wiki`

Needs: requests, wordfreq, nltk, huggingface_hub, pyarrow (for --wiki).
"""
import argparse
import io
import json
import os
import re
import zipfile

import requests

ES_JSONL = "https://kaikki.org/eswiktionary/Espa%C3%B1ol/kaikki.org-dictionary-Espa%C3%B1ol.jsonl"
MUSE = "https://dl.fbaipublicfiles.com/arrival/dictionaries/en-es.txt"
WORDNET = "https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/wordnet.zip"
SKIP_POS = {"name", "character", "symbol", "abbrev", "affix", "prefix", "suffix", "phrase", "proverb", "punct"}


def spanish_dictionary(path):
    from wordfreq import top_n_list
    top = set(top_n_list("es", 40000))
    out, n = {}, 0
    with requests.get(ES_JSONL, stream=True, timeout=60) as r:
        r.raise_for_status()
        for line in r.iter_lines():
            n += 1
            try:
                d = json.loads(line)
            except ValueError:
                continue
            w = d.get("word", "")
            if w not in top or d.get("pos") in SKIP_POS or (w in out and out[w]["gloss"]):
                continue
            gloss = ""
            for s in d.get("senses", []):
                g = (s.get("glosses") or [""])[0].strip()
                if g and 8 <= len(g) <= 220 and not g.lower().startswith(("forma", "plural de", "femenino de", "variante")):
                    gloss = re.sub(r"\s+", " ", g)
                    break
            en = [t["word"] for t in d.get("translations", []) if t.get("lang_code") == "en" and t.get("word")]
            if w in out:
                out[w]["en"] = out[w]["en"] or en[:3]
                continue
            out[w] = {"pos": d.get("pos"), "gloss": gloss, "en": en[:3]}
    json.dump(out, open(path, "w", encoding="utf-8"), ensure_ascii=False)
    print(f"Spanish Wiktionary: read {n:,} entries, kept {len(out):,} words, "
          f"{sum(1 for v in out.values() if v['gloss']):,} with a definition")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--wiki", action="store_true")
    args = ap.parse_args()
    os.makedirs(args.src, exist_ok=True)

    p = os.path.join(args.src, "muse_en_es.txt")
    if not os.path.exists(p):
        open(p, "wb").write(requests.get(MUSE, timeout=120).content)
    print("MUSE: ok")

    wn = os.path.join(args.src, "nltk", "corpora")
    if not os.path.isdir(os.path.join(wn, "wordnet")):
        os.makedirs(wn, exist_ok=True)
        zipfile.ZipFile(io.BytesIO(requests.get(WORDNET, timeout=120).content)).extractall(wn)
        os.chmod(wn, 0o755)
    print("WordNet: ok")

    p = os.path.join(args.src, "es_dict.json")
    if not os.path.exists(p):
        spanish_dictionary(p)

    if args.wiki:
        from huggingface_hub import hf_hub_download
        for f in ("20231101.simple/train-00000-of-00001.parquet", "20231101.es/train-00000-of-00013.parquet"):
            hf_hub_download("wikimedia/wikipedia", f, repo_type="dataset", local_dir=os.path.join(args.src, "wiki"))
        print("Wikipedia: ok")


if __name__ == "__main__":
    main()
