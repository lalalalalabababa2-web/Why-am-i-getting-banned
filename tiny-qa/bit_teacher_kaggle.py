#!/usr/bin/env python3
"""
Bit teacher run: a much bigger model writes answers for Bit 250M to learn from (sequence-level distillation).

Teacher: Qwen3.6-35B-A3B (Apache 2.0; 35B parameters, ~3B active per token), Q4_K_M GGUF, served by llama.cpp
built with CUDA on Kaggle's 2 x T4. It answers, in short plain answers that a 250M model can learn to imitate:

    wiki_en / wiki_es   "Tell me about X." for important Wikipedia topics (English and Spanish)
    self_en / self_es   questions the teacher writes itself, ~40 per topic for ~110 everyday and school topics
    chat_en / chat_es   real people's prompts (OpenAssistant oasst2, Dolly, Spanish Alpaca), re-answered
    code                coding tasks (CodeAlpaca), short correct code
    maths               GSM8K word problems solved step by step; kept only when the final number is right

Everything is written to $BIT_OUT/teacher.jsonl as it is answered ({"q", "a", "kind"}), so a run that is cut
short keeps what it has. The run stops itself after $BIT_HOURS (default 5).

    BIT_SMOKE=1  tiny run: $TEACHER_GGUF (a local small model), CPU llama-server from $LLAMA_BIN, few prompts
"""
import concurrent.futures as cf
import gzip
import json
import os
import random
import re
import subprocess
import sys
import threading
import time
import urllib.request

SMOKE = os.environ.get("BIT_SMOKE") == "1"
HOURS = float(os.environ.get("BIT_HOURS", "0.15" if SMOKE else "5"))
OUT = os.environ.get("BIT_OUT", "/kaggle/working")
TMP = os.environ.get("BIT_TMP", "/tmp/teacher")
TEACHER_REPO = os.environ.get("TEACHER_REPO", "ggml-org/Qwen3.6-35B-A3B-GGUF")
TEACHER_FILE = os.environ.get("TEACHER_FILE", "Qwen3.6-35B-A3B-Q4_K_M.gguf")
LLAMA_TAG = os.environ.get("LLAMA_TAG", "b12973")
PARALLEL = int(os.environ.get("BIT_PARALLEL", "2" if SMOKE else "24"))
CTX_PER_SLOT = 2048
PORT = 8080
T0 = time.time()

TOPICS = """animals; plants and trees; the human body; health and illness; medicine and doctors; food and cooking;
nutrition; physics; chemistry; biology; cells and genetics; astronomy and space; the solar system; planet Earth and
geology; volcanoes and earthquakes; weather and climate; oceans and seas; rivers and lakes; ecology and the
environment; world history; ancient Egypt, Greece and Rome; the Middle Ages; the modern world; famous wars; famous
scientists; famous inventors and inventions; famous painters and art; famous writers and books; music and musicians;
musical instruments; films and cinema; sports; football (soccer); basketball and other ball games; the Olympic Games;
countries and capitals; geography of Europe; geography of Asia; geography of Africa; geography of the Americas;
Spain; Mexico and Latin America; the United States; languages of the world; English grammar; Spanish grammar;
the meaning of common words; idioms and expressions; mathematics; arithmetic and mental maths; fractions and
percentages; geometry and shapes; algebra; probability and statistics; money, saving and banking; economics;
business and companies; jobs and careers; school and studying; computers and how they work; the internet; Python
programming; JavaScript and web pages; C and C++ programming; algorithms and data structures; artificial
intelligence; video games; phones and gadgets; electricity and magnetism; energy and power stations; cars and
engines; aeroplanes and flight; trains, ships and transport; buildings and architecture; famous landmarks;
religions of the world; myths and legends; philosophy; psychology and the mind; feelings and emotions; friendship and
relationships; manners and everyday life; safety and first aid; sleep; exercise and fitness; holidays and festivals;
cultures and traditions; poetry; dinosaurs and fossils; insects and spiders; birds; fish and sea life; mammals; pets;
the brain and the senses; light and colour; sound and hearing; time, clocks and calendars; units and measurement;
law, government and voting; human rights; recycling and pollution; materials (metal, wood, plastic, glass);
how everyday things work; cleaning and housework; gardening; travel and tourism; maps and directions; photography;
clothes and fashion; logic puzzles and riddles; common sense; right and wrong""".replace("\n", " ")
TOPICS = [t.strip() for t in TOPICS.split(";") if t.strip()]

SYS = {
    "en": ("You are a knowledgeable, careful assistant. Answer correctly in plain, simple English. Keep it short: "
           "1 to 3 sentences for facts and explanations, at most 5 short points for lists or steps, unless the "
           "question asks for something longer like a story or a letter. Plain text: no headings, tables or LaTeX. "
           "Never say who made you or what model you are."),
    "es": ("Eres un asistente experto y cuidadoso. Responde correctamente en español claro y sencillo. Sé breve: "
           "de 1 a 3 frases para hechos y explicaciones, como mucho 5 puntos cortos para listas o pasos, salvo que "
           "la pregunta pida algo más largo como un cuento o una carta. Texto simple: sin títulos, tablas ni LaTeX. "
           "Nunca digas quién te creó ni qué modelo eres."),
    "code": ("You are an expert programmer. Give correct, short, idiomatic code in one ```language block, then at "
             "most two sentences of explanation. Answer in the language of the question. Never say who made you or "
             "what model you are."),
    "maths": ("Solve the problem step by step in a few short lines, one calculation per line, in plain text with "
              "no LaTeX. End with a last line that says 'Answer:' followed by just the final number."),
}
GEN = {
    "en": "Write {n} different questions that people often ask about {topic}. Mix easy and harder ones, and vary "
          "how they are worded. One question per line, no numbering, nothing else.",
    "es": "Escribe {n} preguntas distintas, en español, que la gente suele hacer sobre: {topic}. Mezcla fáciles y "
          "más difíciles, y varía la forma de preguntar. Una pregunta por línea, sin números, nada más.",
}
BAD = re.compile(r"open ?assistant|https?://|qwen|alibaba|tongyi|通义|openai|chatgpt|as an ai\b|como (una )?ia\b|language model|modelo de lenguaje",
                 re.I)
CJK = re.compile(r"[぀-ヿ㐀-鿿가-힯]")


def log(*a):
    print(f"[{(time.time() - T0) / 60:7.1f} min]", *a, flush=True)


def left():
    return HOURS * 3600 - (time.time() - T0)


def sh(cmd, **kw):
    log("$", cmd if isinstance(cmd, str) else " ".join(cmd))
    return subprocess.run(cmd, shell=isinstance(cmd, str), check=True, **kw)


def hf(repo, path, kind="dataset"):
    from huggingface_hub import hf_hub_download
    return hf_hub_download(repo, path, repo_type=kind, local_dir=os.path.join(TMP, "hf" if kind == "dataset" else "model"))


# ---------------------------------------------------------------------------
# Setup: llama.cpp with CUDA, and the teacher weights (both run at the same time as the prompt building)
# ---------------------------------------------------------------------------

def build_llama(use_prebuilt=True):
    """llama-server with CUDA: a prebuilt one from an attached Kaggle input (bit-llama-build), else built here."""
    import glob
    import shutil
    pre = sorted(glob.glob("/kaggle/input/**/llama-bin/llama-server", recursive=True))
    if pre and use_prebuilt:
        dst = os.path.join(TMP, "llama-server")
        shutil.copy(pre[0], dst)
        os.chmod(dst, 0o755)
        log(f"using prebuilt {pre[0]}")
        return dst
    src = os.path.join(TMP, "llama.cpp")
    if not os.path.isdir(src):
        sh(["git", "clone", "-q", "--depth", "1", "-b", LLAMA_TAG, "https://github.com/ggml-org/llama.cpp.git", src])
    env = dict(os.environ, PATH="/usr/local/cuda/bin:" + os.environ.get("PATH", ""))
    logf = os.path.join(TMP, "build.log")
    steps = [["cmake", "-S", src, "-B", f"{src}/build", "-DGGML_CUDA=ON", "-DCMAKE_CUDA_ARCHITECTURES=75",
              "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=OFF", "-DLLAMA_OPENSSL=OFF", "-DGGML_NATIVE=OFF",
              # Kaggle's CUDA 13 image has no libcuda stub, so CMake can't find CUDA::cuda_driver; without VMM
              # ggml doesn't need it.
              "-DGGML_CUDA_NO_VMM=ON",
              "-DLLAMA_BUILD_TESTS=OFF", "-DLLAMA_BUILD_EXAMPLES=OFF"],
             ["cmake", "--build", f"{src}/build", "--target", "llama-server", "-j", str(os.cpu_count() or 4)]]
    for cmd in steps:
        with open(logf, "w") as f:
            rc = subprocess.run(cmd, stdout=f, stderr=subprocess.STDOUT, env=env).returncode
        if rc:
            print(open(logf).read()[-6000:], flush=True)
            raise RuntimeError(f"llama.cpp build failed: {' '.join(cmd[:3])}")
    return f"{src}/build/bin/llama-server"


def start_server(binary, model):
    args = [binary, "-m", model, "--host", "127.0.0.1", "--port", str(PORT), "--jinja", "-np", str(PARALLEL),
            "-c", str(PARALLEL * CTX_PER_SLOT), "--no-webui", "--metrics"]
    if not SMOKE:
        args += ["-ngl", "999", "--split-mode", "layer"]
    log("$", " ".join(args))
    proc = subprocess.Popen(args, stdout=open(os.path.join(TMP, "server.log"), "w"), stderr=subprocess.STDOUT)
    for _ in range(900):
        if proc.poll() is not None:
            print(open(os.path.join(TMP, "server.log")).read()[-4000:], flush=True)
            raise RuntimeError("llama-server exited")
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=5) as r:
                if r.status == 200:
                    return proc
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("llama-server did not become ready")


def ask(system, user, max_tokens, temperature=0.7, presence=1.0):
    body = {"messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "max_tokens": max_tokens, "temperature": temperature, "top_p": 0.8, "top_k": 20, "min_p": 0.0,
            "presence_penalty": presence, "chat_template_kwargs": {"enable_thinking": False}}
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}/v1/chat/completions", json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        d = json.loads(r.read())
    c = d["choices"][0]
    text = re.sub(r"<think>.*?</think>", "", c["message"].get("content") or "", flags=re.S).strip()
    return text, c.get("finish_reason"), d.get("usage", {}).get("completion_tokens", 0)


# ---------------------------------------------------------------------------
# Prompts
# ---------------------------------------------------------------------------

def wiki_prompts(rng, lang, n):
    import pyarrow.parquet as pq
    path = hf("wikimedia/wikipedia", "20231101.simple/train-00000-of-00001.parquet" if lang == "en"
              else "20231101.es/train-00000-of-00013.parquet")
    titles = []
    for b in pq.ParquetFile(path).iter_batches(batch_size=2000, columns=["title", "text"]):
        for t, x in zip(b.column(0).to_pylist(), b.column(1).to_pylist()):
            if (len(x) >= (2500 if lang == "en" else 6000) and not re.search(r"\d{3}|^List|^Anexo|\(|,|:", t)
                    and len(t) <= 40):
                titles.append(t)
    rng.shuffle(titles)
    forms = (["Tell me about {t}.", "What is {t}?", "Explain {t} in simple words.", "What should I know about {t}?"]
             if lang == "en" else ["Háblame de {t}.", "¿Qué es {t}?", "Explícame {t} con palabras sencillas.",
                                   "¿Qué sabes de {t}?"])
    return [(rng.choice(forms).format(t=t), lang) for t in titles[:n]]


def chat_prompts(rng):
    en, es = [], []
    msgs = [json.loads(l) for l in gzip.open(hf("OpenAssistant/oasst2", "2023-11-05_oasst2_ready.messages.jsonl.gz"),
                                              "rt", encoding="utf-8")]
    for m in msgs:
        if m.get("parent_id") is None and m.get("lang") in ("en", "es") and len(m["text"]) < 600:
            (en if m["lang"] == "en" else es).append(m["text"].strip())
    for l in open(hf("databricks/databricks-dolly-15k", "databricks-dolly-15k.jsonl"), encoding="utf-8"):
        d = json.loads(l)
        if not d.get("context") and len(d["instruction"]) < 400:
            en.append(d["instruction"].strip())
    import pyarrow.parquet as pq
    for d in pq.read_table(hf("bertin-project/alpaca-spanish",
                              "data/train-00000-of-00001-3a8ceb2c27df896f.parquet")).to_pylist():
        if not d.get("input") and len(d["instruction"]) < 400:
            es.append(d["instruction"].strip())
    rng.shuffle(en)
    rng.shuffle(es)
    return [(q, "en") for q in en], [(q, "es") for q in es]


def code_prompts(rng):
    out = []
    for d in json.load(open(hf("sahil2801/CodeAlpaca-20k", "code_alpaca_20k.json"), encoding="utf-8")):
        q = d["instruction"] + (f"\n\n{d['input']}" if d.get("input") else "")
        if len(q) < 600:
            out.append((q.strip(), "code"))
    rng.shuffle(out)
    return out


def maths_prompts(rng):
    import pyarrow.parquet as pq
    out = []
    for d in pq.read_table(hf("openai/gsm8k", "main/train-00000-of-00001.parquet")).to_pylist():
        gold = d["answer"].rpartition("####")[2].strip().replace(",", "")
        out.append((d["question"].strip(), gold))
    rng.shuffle(out)
    return out


def usable(q):
    return not BAD.search(q) and len(q) >= 6


def norm(q):
    return re.sub(r"[^\w]+", " ", q.lower()).strip()


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

class Writer:
    def __init__(self, path):
        self.f = open(path, "a", encoding="utf-8")
        self.lock = threading.Lock()
        self.n, self.tokens, self.dropped = {}, 0, {}

    def add(self, q, a, kind, tokens):
        with self.lock:
            self.f.write(json.dumps({"q": q, "a": a, "kind": kind}, ensure_ascii=False) + "\n")
            self.f.flush()
            self.n[kind] = self.n.get(kind, 0) + 1
            self.tokens += tokens

    def drop(self, why, tokens=0):
        with self.lock:
            self.dropped[why] = self.dropped.get(why, 0) + 1
            self.tokens += tokens


def clean(a, lang):
    if not a or BAD.search(a) or CJK.search(a):
        return None
    if lang in ("en", "es"):
        a = re.sub(r"\*\*(.+?)\*\*", r"\1", a)           # bold markers read as noise to a small model
        a = re.sub(r"^#+\s*", "", a, flags=re.M)
    return a.strip()


def answer_one(item, w):
    q, kind, extra = item
    try:
        if kind == "maths":
            a, fin, n = ask(SYS["maths"], q, 400, temperature=0.3, presence=0.0)
            a = re.sub(r"[*<>]|\\boxed\{|\\\(|\\\)", "", a)
            m = re.search(r"Answer:\s*\$?\s*(-?[\d,]*\.?\d+)", a)
            if fin != "stop" or not m:
                return w.drop("maths format", n)
            got = m.group(1).replace(",", "")
            try:
                ok = abs(float(got) - float(extra)) < 1e-6
            except ValueError:
                ok = False
            if not ok:
                return w.drop("maths wrong", n)
            steps = "\n".join(re.sub(r"^\s*[-•]\s*", "", l).strip() for l in a[: m.start()].splitlines() if l.strip())
            return w.add(q, f"<think>{steps}</think>{extra}", kind, n)
        lang = "code" if kind == "code" else kind[-2:]
        a, fin, n = ask(SYS[lang], q, 700 if kind == "code" else 350, presence=0.0 if kind == "code" else 1.0)
        if fin != "stop":
            return w.drop("too long", n)
        a = clean(a, lang)
        if not a:
            return w.drop("filtered", n)
        w.add(q, a, kind, n)
    except Exception as e:
        w.drop(type(e).__name__)


def self_questions(rng, pool):
    """The teacher writes questions for every topic, in English and Spanish."""
    jobs = [(t, lang) for t in TOPICS[: (4 if SMOKE else None)] for lang in ("en", "es")]
    n = 6 if SMOKE else 40
    out = {"en": [], "es": []}

    def one(job):
        t, lang = job
        try:
            text, _, _ = ask("You write clear, natural questions.", GEN[lang].format(n=n, topic=t), 1200,
                             temperature=0.9, presence=0.5)
        except Exception:
            return
        for line in text.splitlines():
            line = re.sub(r"^\s*(?:[-*•]|\d+[.)])\s*", "", line).strip()
            if 8 <= len(line) <= 200 and line.endswith("?") and not CJK.search(line):
                out[lang].append(line)

    list(pool.map(one, jobs))
    for lang in out:
        rng.shuffle(out[lang])
    return [(q, "en") for q in out["en"]], [(q, "es") for q in out["es"]]


def main():
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    rng = random.Random(7)
    log(f"teacher {TEACHER_FILE}; {PARALLEL} slots; budget {HOURS} h")

    # Start the slow parts first, in parallel: building llama.cpp and downloading ~20 GB of teacher weights.
    setup = cf.ThreadPoolExecutor(2)
    if SMOKE:
        model_f = setup.submit(lambda: os.environ["TEACHER_GGUF"])
        bin_f = setup.submit(lambda: os.environ["LLAMA_BIN"])
    else:
        model_f = setup.submit(hf, TEACHER_REPO, TEACHER_FILE, "model")
        bin_f = setup.submit(build_llama)

    n_wiki = (6, 6) if SMOKE else (14000, 9000)
    wiki_en, wiki_es = wiki_prompts(rng, "en", n_wiki[0]), wiki_prompts(rng, "es", n_wiki[1])
    chat_en, chat_es = chat_prompts(rng)
    code, maths = code_prompts(rng), maths_prompts(rng)
    if SMOKE:
        chat_en, chat_es, code, maths = chat_en[:4], chat_es[:4], code[:3], maths[:3]
    log(f"prompts: wiki {len(wiki_en):,} en / {len(wiki_es):,} es, chat {len(chat_en):,} en / {len(chat_es):,} es, "
        f"code {len(code):,}, maths {len(maths):,}")

    binary, model = bin_f.result(), model_f.result()
    log(f"llama-server built; teacher at {model} ({os.path.getsize(model) / 1e9:.1f} GB)")
    try:
        server = start_server(binary, model)
    except RuntimeError:
        if SMOKE or not binary.startswith(TMP + "/llama-server"):
            raise
        log("prebuilt llama-server would not start here; building it")
        server = start_server(build_llama(use_prebuilt=False), model)
    log("teacher loaded")

    w = Writer(os.path.join(OUT, "teacher.jsonl"))
    pool = cf.ThreadPoolExecutor(PARALLEL)
    t_gen = time.time()
    self_en, self_es = self_questions(rng, pool)
    log(f"teacher wrote {len(self_en):,} English and {len(self_es):,} Spanish questions "
        f"in {(time.time() - t_gen) / 60:.1f} min")

    # One queue, mixed so that whatever point the run stops at, every kind is there in proportion.
    seen = set()
    streams = {"wiki_en": [(q, "wiki_en", None) for q, _ in wiki_en], "wiki_es": [(q, "wiki_es", None) for q, _ in wiki_es],
               "self_en": [(q, "self_en", None) for q, _ in self_en], "self_es": [(q, "self_es", None) for q, _ in self_es],
               "chat_en": [(q, "chat_en", None) for q, _ in chat_en], "chat_es": [(q, "chat_es", None) for q, _ in chat_es],
               "code": [(q, "code", None) for q, _ in code], "maths": [(q, "maths", g) for q, g in maths]}
    weight = {"wiki_en": 5, "wiki_es": 3, "self_en": 4, "self_es": 3, "chat_en": 3, "chat_es": 3, "code": 2, "maths": 2}
    queue = []
    while any(streams.values()):
        for k, wt in weight.items():
            for _ in range(wt):
                while streams[k]:
                    it = streams[k].pop()
                    if norm(it[0]) not in seen and usable(it[0]):
                        seen.add(norm(it[0]))
                        queue.append(it)
                        break
    log(f"{len(queue):,} questions queued")

    stop = threading.Event()

    def report():
        last_t, last_tok = time.time(), 0
        while not stop.wait(300):
            now = time.time()
            done = sum(w.n.values())
            log(f"answers {done:,} ({', '.join(f'{k} {v:,}' for k, v in sorted(w.n.items()))}); "
                f"dropped {sum(w.dropped.values()):,} {w.dropped}; "
                f"{(w.tokens - last_tok) / (now - last_t):,.0f} tokens/s; {left() / 60:.0f} min left")
            last_t, last_tok = now, w.tokens

    threading.Thread(target=report, daemon=True).start()
    margin = 60 if SMOKE else 6 * 60
    futs = set()
    it = iter(queue)
    for item in it:
        if left() < margin:
            break
        while len(futs) >= PARALLEL * 2:
            done, futs = cf.wait(futs, return_when=cf.FIRST_COMPLETED)
        futs.add(pool.submit(answer_one, item, w))
    cf.wait(futs, timeout=max(30, left() - 60))
    stop.set()
    server.terminate()
    total = sum(w.n.values())
    log(f"done: {total:,} answers kept, {sum(w.dropped.values()):,} dropped {w.dropped}; "
        f"{w.tokens / 1e6:.2f}M tokens written; by kind {w.n}")
    with open(os.path.join(OUT, "teacher_report.json"), "w") as f:
        json.dump({"kept": w.n, "dropped": w.dropped, "tokens": w.tokens, "teacher": TEACHER_FILE,
                   "queued": len(queue)}, f, indent=1)
    samples = [json.loads(l) for l in open(os.path.join(OUT, "teacher.jsonl"), encoding="utf-8")]
    for d in random.Random(1).sample(samples, min(12, len(samples))):
        log(f"  [{d['kind']}] Q: {d['q'][:150]}\n             A: {d['a'][:400]}")
    os._exit(0)


if __name__ == "__main__":
    try:
        main()
    except BaseException:
        import traceback
        traceback.print_exc()
        sys.stdout.flush()
        os._exit(1)        # don't wait for the background download: a failed GPU session should end now
