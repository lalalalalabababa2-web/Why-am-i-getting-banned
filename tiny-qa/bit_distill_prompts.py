"""Prompts for the distillation run (bit_distill_kaggle.py): Bit answers them, Qwen4-35B-A3B scores every token.

    python3 -I bit_distill_prompts.py OUT.jsonl [PREV.jsonl]

With PREV (an earlier round's prompts.jsonl), its lines are kept as they are, first, and only the research rows are
built and added after them: a running distillation's answers point at prompts by line number.

Training splits only, decontaminated against the check sets exactly as bit_cpu_sft_data.tasks() does (a different
seed from the RL round, so mostly other prompts):
  maths      GSM8K train
  code       MBPP train/validation/prompt
  grammar    CoEdIT train corrections
  translate  Tatoeba train, English to and from 8 languages
  claims     ARC "<answer>, right?"
  chat       Dolly 15k (CC BY-SA 3.0): brainstorming, creative writing, classification, and summarising, extracting or
             answering from a given text. Not its open questions: a teacher that knows far more facts would teach Bit
             to guess where it should say "I don't know" (Natural Questions is left out for the same reason).
             Prompts about the assistant itself (who are you, your name, AI, ...) are dropped: the teacher would
             answer them as Qwen.
  reason     with thinking on (the app's Think button): GSM8K train (other problems than maths), MATH train levels 1-3
             (no diagrams), AQuA-RAT train, CommonsenseQA train and ARC-Challenge train as multiple choice. Bit thinks,
             the teacher (at its "high" reasoning effort) reads every thought.
  research   the app's web search, as the app lays it out (WebSearch.prompt: "Web results (searched today, <date>):",
             numbered "[n] <site>: <passage>" sources, its instructions, then the message): HotpotQA train
             (distractor setting, CC BY-SA 4.0: two pages needed for the answer and two that are not) and SQuAD 2.0
             train (CC BY-SA 4.0: one page with the answer, or pages without it, where the reply is that the results
             don't cover it). The teacher answers from the sources, cited [1]-style, as the app asks.
Each line: {"kind", "msgs", "max_tokens"}, plus "think": true for the reason rows.
"""
import json
import os
import random
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bit_cpu_sft_data as D  # noqa: E402

L = D.L
SIZES = {"maths": 700, "code": 400, "grammar": 400, "translate": 192, "claims": 250, "facts": 0}
CHAT = 500
MAXTOK = {"maths": 512, "code": 512, "grammar": 160, "translate": 128, "claims": 160, "chat": 512, "reason": 1536,
          "research": 320}
RESEARCH = {"hotpot": 240, "squad": 80, "squad_none": 80}
# WebSearch.prompt()'s words for a question (not a task or a search for links), word for word
WEB_ASK = ("Using these web results, answer the message below in your own words, the way you would reply without "
           "them: the answer itself first, then the details that matter in a few short sentences or bullet points, "
           "with no headings or labels. If it is just a name or a topic, explain what it is. Do not copy or list the "
           "results; put [1]-style citations after the facts they support. They are from today and newer than your "
           "training: where they differ from what you remember, they are right. Give only links that appear in them, "
           "and if they do not cover it, say so in a few words.")
MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
REASON = {"gsm8k": 250, "math": 300, "aqua": 100, "csqa": 75, "arc": 75}
SELF = re.compile(r"\b(who are you|are you|your name|yourself|you are|chat ?bot|language model|assistant|qwen|bit\b|"
                  r"ai\b|artificial intelligence)", re.I)


def chat_prompts(rnd, n):
    rows = L.ds_jsonl("databricks/databricks-dolly-15k", "databricks-dolly-15k.jsonl")
    keep = {"brainstorming", "creative_writing", "classification", "summarization", "information_extraction",
            "closed_qa"}
    out = []
    for r in rows:
        if r["category"] not in keep or SELF.search(r["instruction"]) or SELF.search(r.get("context") or ""):
            continue
        q = r["instruction"].strip() + (f"\n\n{r['context'].strip()}" if (r.get("context") or "").strip() else "")
        if 10 < len(q) < 2500:
            out.append({"kind": "chat", "msgs": [{"role": "user", "content": q}]})
    rnd.shuffle(out)
    return out[:n]


def choices(q, labels, texts):
    return q.strip() + "\n" + "\n".join(f"{a}) {t.strip()}" for a, t in zip(labels, texts)) + \
        "\nAnswer with the letter of the right choice."


def reason_prompts(rnd, used):
    """Thinking-mode prompts; used: the normalised prompts already taken (the maths and claims rows)."""
    DEV, dn = D.dev_text(), D.dn
    ok = lambda q: dn(q) not in DEV and dn(q) not in used and not D.L_HELD(q)
    out = []

    def take(name, items):
        """items: (the question alone, the prompt)."""
        qs = list(dict.fromkeys(q for stem, q in items if ok(stem)))
        rnd.shuffle(qs)
        out.extend(qs[:REASON[name]])

    take("gsm8k", [(r["question"], r["question"].strip()) for r in L.ds_table("openai/gsm8k", "main/", ("train",))])
    take("math", [(r["problem"], r["problem"].strip()) for sub in ("algebra", "counting_and_probability", "geometry",
                                                   "intermediate_algebra", "number_theory", "prealgebra", "precalculus")
                  for r in L.ds_table("EleutherAI/hendrycks_math", f"{sub}/", ("train",))
                  if r["level"] in ("Level 1", "Level 2", "Level 3") and "[asy]" not in r["problem"]
                  and len(r["problem"]) < 1500])
    take("aqua", [(r["question"], choices(r["question"], [o.split(")", 1)[0] for o in r["options"]],
                          [o.split(")", 1)[1] for o in r["options"]]))
                  for r in L.ds_table("deepmind/aqua_rat", "raw/", ("train",)) if all(")" in o for o in r["options"])])
    take("csqa", [(r["question"], choices(r["question"], r["choices"]["label"], r["choices"]["text"]))
                  for r in L.ds_table("tau/commonsense_qa", "data/", ("train",))])
    take("arc", [(r["question"], choices(r["question"], r["choices"]["label"], r["choices"]["text"]))
                 for r in L.ds_table("allenai/ai2_arc", "ARC-Challenge/", ("train",))])
    return [{"kind": "reason", "think": True, "msgs": [{"role": "user", "content": q}]} for q in out]


CLIP = 480          # characters per source: four of them, the instructions and a 320-token reply fit in 1024 tokens


def clip(text, at=0):
    """CLIP characters of text, from the sentence that holds position at, cut at a word."""
    if len(text) <= CLIP:
        return text.strip()
    if at:                                  # from the start of the sentence at "at"
        i = text.rfind(". ", 0, at)
        text = text[i + 2 if i >= 0 else 0:]
    return text[:CLIP].rsplit(" ", 1)[0].strip() + " …"


def web_prompt(rnd, pages, question):
    """pages: (title, text); laid out as the app's search results, then its instructions, then the question."""
    date = f"{rnd.choice(MONTHS)} {rnd.randint(1, 28)}, {rnd.choice((2025, 2026))}"
    src = "\n".join(f"[{n + 1}] en.wikipedia.org: {t}. {x}" for n, (t, x) in enumerate(pages))
    return f"Web results (searched today, {date}):\n{src}\n\n{WEB_ASK}\n\n{question.strip()}"


def research_prompts(rnd):
    DEV, dn = D.dev_text(), D.dn
    ok = lambda q: dn(q) not in DEV and not D.L_HELD(q)
    out = []
    hp = [r for r in L.ds_table("hotpotqa/hotpot_qa", "distractor/", ("train",)) if ok(r["question"])]
    rnd.shuffle(hp)
    for r in hp[:RESEARCH["hotpot"]]:
        sents = dict(zip(r["context"]["title"], r["context"]["sentences"]))
        need = {}
        for t, i in zip(r["supporting_facts"]["title"], r["supporting_facts"]["sent_id"]):
            if t in sents and i < len(sents[t]):
                need.setdefault(t, []).append(i)
        if len(need) < 2:
            continue

        def page(t):
            ss, ids = sents[t], need.get(t)
            if not ids:
                return t, clip("".join(ss))
            text = "".join(ss[:max(ids) + 1])
            return t, clip(text, len("".join(ss[:min(ids)])) if len(text) > CLIP else 0)

        other = [t for t in sents if t not in need]
        rnd.shuffle(other)
        pages = [page(t) for t in list(need) + other[:2]]
        rnd.shuffle(pages)
        out.append(web_prompt(rnd, pages, r["question"]))
    sq = [r for r in L.ds_table("rajpurkar/squad_v2", "squad_v2/", ("train",)) if ok(r["question"])]
    rnd.shuffle(sq)
    has = [r for r in sq if r["answers"]["text"]][:RESEARCH["squad"]]
    none = [r for r in sq if not r["answers"]["text"]][:RESEARCH["squad_none"]]
    for r in has + none:           # its own page (no answer in it, for the unanswerable ones) and two other articles'
        at = r["answers"]["answer_start"][0] if r["answers"]["text"] else 0
        others = [o for o in rnd.sample(sq, 12) if o["title"] != r["title"]][:2]
        pages = [(r["title"].replace("_", " "), clip(r["context"], at))] + \
                [(o["title"].replace("_", " "), clip(o["context"])) for o in others]
        rnd.shuffle(pages)
        out.append(web_prompt(rnd, pages, r["question"]))
    rnd.shuffle(out)
    return [{"kind": "research", "msgs": [{"role": "user", "content": q}], "max_tokens": MAXTOK["research"]} for q in out]


def main(out_path, prev=None):
    if prev:                       # an earlier round's lines, kept as they are, first
        lines = [x for x in open(prev) if x.strip()]
        with open(out_path, "w") as f:
            f.writelines(lines)
            for r in research_prompts(random.Random(34)):
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(len(lines), "rows kept, research added ->", out_path)
        return
    T = D.tasks(seed=31, sizes=SIZES)
    rows = [{"kind": k, "msgs": t["msgs"]} for k in ("maths", "code", "grammar", "translate", "claims") for t in T[k]]
    rows += chat_prompts(random.Random(31), CHAT)
    used = {D.dn(r["msgs"][0]["content"]) for r in rows} | {D.dn(t["msgs"][0]["content"].split("\nI think it's")[0])
                                                             for t in T["claims"]}
    rows += reason_prompts(random.Random(33), used)
    for r in rows:
        r["max_tokens"] = MAXTOK[r["kind"]]
    random.Random(32).shuffle(rows)
    rows += research_prompts(random.Random(34))         # after: round 1's rows keep their line numbers
    with open(out_path, "w") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    print({k: sum(r["kind"] == k for r in rows) for k in MAXTOK}, "->", out_path)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
