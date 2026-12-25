"""Bit 4B: on-policy distillation from Qwen4-35B-A3B, for a Kaggle GPU notebook (T4 x2, Internet on, the HF_TOKEN
secret). Run it again to carry on where a stopped session left off.

How it works: Bit answers the prompts itself (DISTILL_N answers each). The teacher, Qwen4-35B-A3B (Apache 2.0; 35B parameters,
about 3B used per token), then reads every answer and gives, at each of Bit's tokens, its log-prob of the token Bit
wrote and its DISTILL_TOPK most likely tokens there (teacher_score.cpp). Bit is trained towards the teacher's next-token
distribution at every token it wrote: reverse KL over the teacher's top tokens plus one bucket for all the others
(on-policy distillation, as in GKD, Agarwal et al. 2024). Because the answers are Bit's own, the teacher corrects the
mistakes Bit actually makes, where it makes them, instead of showing it answers it couldn't have written.

The two share a tokenizer: Qwen4's tokenizer-compat files are Qwen3.5's (Bit's base) id for id, so the teacher's
token ids are Bit's. Each reads its own chat format (Bit's prompt is what the app sends; the teacher's has its
"Reasoning effort is set to off." system line, or "high" for the thinking rows), followed by the same answer tokens.

Reasoning: the "reason" rows (marked "think") are asked with thinking on, as the app's Think button does. Bit thinks,
and the teacher scores every thought token as well as the answer. The two lay out a thought differently (Bit:
"<think>\n...\n</think>\n\n", Qwen4: "<think>...</think>"), so the tokens just before and just after "</think>" are
left out of the loss; "</think>" itself is kept, since where to stop thinking is the teacher's to teach.

Looped layers: a second student, trained after the first on the same teacher scores, runs one block of its layers
twice in a row with the same weights (DEST/loop.txt, e.g. "12-19x2": layers 12 to 19, twice). It gets more compute per
token from the same parameters. Its LoRA is shared by both passes, so merged, the repeated layers stay one set of
weights: lora_loop.safetensors. Blocks of whole groups of four keep Qwen3.5's three-linear-one-full layer pattern.

Prompts (bit4b/distill-in/prompts.jsonl, built by bit_distill_prompts.py): training splits only, decontaminated
against every check set; GSM8K, MBPP, CoEdIT, Tatoeba, ARC claims and Dolly chat prompts. No fact questions: a teacher
that knows far more facts would teach Bit to guess where it should say "I don't know".

Phases, each kept in WORK and uploaded to DEST in the private work repo as it finishes (a new session downloads what
is there and carries on):
  build    llama.cpp (LLAMA_REF, default master: Qwen4 needs PR 33626, Dec 2026, or later) with CUDA for the T4
           (sm_75): llama-server, and llama-teacher-score (teacher_score.cpp added to its tools/)
  sample   BASE (the merged Bit named in DEST/base.txt) converted to Q8_0, one llama-server per T4, temperature
           DISTILL_TEMP
  score    the teacher (DISTILL_TEACHER quant from unsloth's GGUFs: layers on both T4s, its n-gram table read from disk
           as needed; a smaller quant if the disk is short)
  train    a rank-16 LoRA (alpha 32, merge at 1.0) on BASE in fp16, one copy per T4 with their gradients summed, one
           epoch; lora_distill.safetensors every DISTILL_SAVE steps, lora_distill_half.safetensors at half way
Uploads to DEST: samples.jsonl, scores.bin, lora_distill.safetensors, lora_distill_half.safetensors, opt.pt,
lora_loop.safetensors, opt_loop.pt, state.json, stats.json, distill.log ("DISTILL DONE" at the end).

Steering from the work repo, without touching the notebook: DEST/base.txt (required: the merged Bit folder to distil,
e.g. bit4b/rl1; the run waits for it), DEST/budget_h.txt (the GPU hours left this week) and DEST/loop.txt (the
looped student's block, or "off"). Later rounds: IN/dest.txt names the round's DEST (round 1: bit4b/distill), and
DEST/n.txt (answers per prompt: a raised N keeps the answers and scores copied in from a round before and adds the
rest), DEST/arms.txt ("plain,loop"), DEST/steps.txt (steps per student, past one pass if need be; 0 = one pass) and
DEST/init_<arm>.txt (a LoRA in the work repo to start that student from), DEST/keep_stop.txt ("0": no loss at the
token where Bit stopped, so the teacher can't stretch its answers). IN/run.json hands
the run over to another script (see hand_over). Replaced versions of DEST's files are
permanently deleted from the repo after each upload: the private storage quota counts every version.
Env: BUDGET_H (11.3), WORK (/kaggle/working), BIG (/tmp/distill: the large downloads), DEST (IN/dest.txt),
NO_UPLOAD=1, LLAMA_REF (master), DISTILL_BASE (used when there is no base.txt), DISTILL_N (2 answers per prompt),
DISTILL_TEMP (0.9), DISTILL_LR (5e-5), DISTILL_ACCUM (16 sequences per step), DISTILL_TOPK (16), DISTILL_MAXLEN
(1024; DISTILL_MAXLEN_THINK 2048 for the thinking rows), DISTILL_SAVE (25), DISTILL_UPLOAD_S (3600), DISTILL_TEACHER (UD-Q4_K_M), DISTILL_LOOP.
Local dry run: SMOKE=1 (the first SMOKE_N prompts; Bit itself as the teacher, or the GGUF in SMOKE_TEACHER) with
MODEL_DIR, LLAMA_BIN (a folder with llama-server and llama-teacher-score), LLAMA_SRC (a llama.cpp checkout, for its
GGUF converter), PROMPTS, TS_CPP.
"""
import gc
import json
import math
import os
import random
import shutil
import struct
import subprocess
import sys
import threading
import time
import traceback
import urllib.request
from concurrent.futures import ThreadPoolExecutor

T0 = time.time()
E = os.environ.get
SMOKE = E("SMOKE") == "1"
WORK, BIG = E("WORK", "/kaggle/working"), E("BIG", "/tmp/distill")
REPO, IN = "Jaydonpalmer/bit-2b-liquid-work", "bit4b/distill-in"
DEST = E("DEST", "bit4b/distill-smoke" if SMOKE else "")           # else IN/dest.txt, after the imports
NO_UPLOAD = E("NO_UPLOAD") == "1"
BUDGET = float(E("BUDGET_H", "11.3"))
N, TEMP = int(E("DISTILL_N", "2")), float(E("DISTILL_TEMP", "0.9"))
LR, ACCUM = float(E("DISTILL_LR", "5e-5")), int(E("DISTILL_ACCUM", "16"))
TOPK, MAXLEN, SAVE = int(E("DISTILL_TOPK", "16")), int(E("DISTILL_MAXLEN", "1024")), int(E("DISTILL_SAVE", "25"))
MAXLEN_THINK, CHUNK = int(E("DISTILL_MAXLEN_THINK", "2048")), 256     # CHUNK: answer tokens per piece of the loss
TEACHER_REPO, TEACHER = "unsloth/Qwen4-35B-A3B-GGUF", E("DISTILL_TEACHER", "UD-Q4_K_M")
QUANTS = ["UD-Q4_K_XL", "UD-Q4_K_M", "UD-Q4_K_S", "UD-IQ4_NL", "UD-IQ4_XS"]     # largest first: the fallbacks
LLAMA_REF = E("LLAMA_REF", "master")
UPLOAD_S = int(E("DISTILL_UPLOAD_S", "3600"))      # training checkpoints to the repo at most this often
RANK, ALPHA = 16, 32
TARGETS = ("in_proj_qkv", "in_proj_z", "out_proj", "q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj",
           "down_proj")
os.makedirs(WORK, exist_ok=True)
os.makedirs(BIG, exist_ok=True)
try:
    from kaggle_secrets import UserSecretsClient
    os.environ.setdefault("HF_TOKEN", UserSecretsClient().get_secret("HF_TOKEN"))
except Exception:
    pass
TOK = E("HF_TOKEN")
os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")
os.environ.setdefault("USE_HUB_KERNELS", "NO")      # the hub fla kernel breaks on Kaggle's Triton; torch path instead

import numpy as np  # noqa: E402
import torch  # noqa: E402
from huggingface_hub import HfApi, CommitOperationAdd, hf_hub_download, snapshot_download  # noqa: E402
from safetensors.torch import load_file, save_file  # noqa: E402
from transformers import AutoModelForImageTextToText, AutoProcessor, AutoTokenizer  # noqa: E402

api = HfApi(token=TOK)


def hand_over():
    """IN/run.json {"script": a file in the work repo, "env": {...}}: run that script instead of a distillation. The
    notebook always downloads this file, so what a run does is set from the work repo."""
    if DEST or SMOKE or not api.file_exists(REPO, f"{IN}/run.json"):
        return
    spec = json.load(open(hf_hub_download(REPO, f"{IN}/run.json", token=TOK, local_dir=f"{BIG}/in", force_download=True)))
    p = hf_hub_download(REPO, spec["script"], token=TOK, local_dir=f"{BIG}/in", force_download=True)
    print("running", spec["script"], json.dumps(spec["env"]), flush=True)
    os.environ.update(spec["env"])
    os.execv(sys.executable, [sys.executable, p])


hand_over()
if not DEST:      # IN/dest.txt names this round's folder (round 1: bit4b/distill), so a new round needs no notebook change
    try:
        DEST = open(hf_hub_download(REPO, f"{IN}/dest.txt", token=TOK, local_dir=f"{BIG}/in")).read().strip()
    except Exception:
        DEST = "bit4b/distill"
F = {k: os.path.join(WORK, v) for k, v in dict(
    samples="samples.jsonl", scores="scores.bin", lora="lora_distill.safetensors", half="lora_distill_half.safetensors",
    opt="opt.pt", lora_loop="lora_loop.safetensors", opt_loop="opt_loop.pt", state="state.json", stats="stats.json",
    vteach="vteach.jsonl", log="distill.log").items()}

# ---------------------------------------------------------------- carry on from the last session
if not NO_UPLOAD and not os.path.exists(F["state"]):
    for k in F:
        try:
            # shutil.move: BIG and WORK are different disks on Kaggle, where os.replace fails
            shutil.move(hf_hub_download(REPO, f"{DEST}/{os.path.basename(F[k])}", token=TOK, local_dir=f"{BIG}/prev"),
                        F[k])
        except Exception as e:
            print("carry on:", os.path.basename(F[k]), "not restored:", type(e).__name__, str(e)[:200], flush=True)
LOGF = open(F["log"], "a")
LOG_LOCK = threading.Lock()


def log(*a):
    s = f"[{(time.time() - T0) / 3600:5.2f} h] " + " ".join(str(x) for x in a)
    with LOG_LOCK:
        print(s, flush=True)
        LOGF.write(s + "\n")
        LOGF.flush()


def hours():
    return (time.time() - T0) / 3600


def upload(keys, msg):
    if NO_UPLOAD:
        return
    try:
        api.create_commit(REPO, [CommitOperationAdd(path_in_repo=f"{DEST}/{os.path.basename(F[k])}", path_or_fileobj=F[k])
                                 for k in keys if os.path.exists(F[k])], commit_message=msg)
        log("uploaded", ", ".join(keys))
    except Exception as e:
        log("UPLOAD FAILED (files kept in", WORK, "):", str(e)[:300])
        return
    prune()


def prune():
    """Free the replaced versions of DEST's files: the private storage quota counts every version ever uploaded.
    Only files under DEST whose content is no longer anywhere in the repo's current tree."""
    try:
        live = {f.lfs.sha256 for f in api.list_repo_tree(REPO, recursive=True) if getattr(f, "lfs", None)}
        old = [f for f in api.list_lfs_files(REPO) if f.filename.startswith(DEST + "/") and f.file_oid not in live]
        if old:
            api.permanently_delete_lfs_files(REPO, old)
            log(f"freed {sum(f.size for f in old) / 1e9:.2f} GB of replaced versions")
    except Exception as e:
        log("prune skipped:", type(e).__name__, str(e)[:200])


def _heartbeat():
    while True:
        time.sleep(900)
        try:
            api.upload_file(path_or_fileobj=F["log"], path_in_repo=f"{DEST}/distill.log", repo_id=REPO,
                            commit_message="distill: log")
        except Exception:
            pass


def _died(t, e, tb):
    log("STOPPED:", "".join(traceback.format_exception(t, e, tb)))
    upload(["log"], "distill: log (stopped)")
    sys.__excepthook__(t, e, tb)


if not NO_UPLOAD:
    threading.Thread(target=_heartbeat, daemon=True).start()
sys.excepthook = _died


def setting(name, default):
    """DEST/<name> in the work repo, else the default: lets a run be steered without touching the notebook."""
    if NO_UPLOAD:
        return default
    try:
        return open(hf_hub_download(REPO, f"{DEST}/{name}", token=TOK, local_dir=f"{BIG}/prev")).read().strip()
    except Exception:
        return default


def fetch(name, env):
    """An input file: a local path from the environment (dry runs), else IN/<name> in the work repo."""
    return E(env) or hf_hub_download(REPO, f"{IN}/{name}", token=TOK, local_dir=f"{BIG}/in")


def sh(cmd, logfile=None, **kw):
    log("$", cmd if isinstance(cmd, str) else " ".join(cmd))
    if logfile is None:
        return subprocess.run(cmd, shell=isinstance(cmd, str), check=True, **kw)
    with open(logfile, "w") as f:
        rc = subprocess.run(cmd, shell=isinstance(cmd, str), stdout=f, stderr=subprocess.STDOUT, **kw).returncode
    if rc:
        print(open(logfile).read()[-6000:], flush=True)
        raise RuntimeError(f"failed ({rc}): {cmd if isinstance(cmd, str) else ' '.join(cmd[:4])}")


def jsonl(path):
    return [json.loads(x) for x in open(path) if x.strip()] if os.path.exists(path) else []


def free_gb(path):
    return shutil.disk_usage(path).free / 1e9


BUDGET = float(setting("budget_h.txt", BUDGET))
N = int(setting("n.txt", N))                       # raised in a later round: only the new answers are sampled and scored
RUN = setting("arms.txt", "plain,loop").split(",")  # which students this round trains
STEPS = int(setting("steps.txt", "0"))             # steps per student (0: one pass over the answers)
KEEP_STOP = setting("keep_stop.txt", "1")          # "0": no loss where Bit stopped (see load_scored)
VISION = int(E("DISTILL_VISION") or setting("vision.txt", "0"))   # picture prompts the teacher answers (IN/vision.jsonl)
BASE = setting("base.txt", E("DISTILL_BASE", "smoke" if SMOKE else ""))
LOOP = E("DISTILL_LOOP", "1-2x2" if SMOKE else "16-19x2")      # DEST/loop.txt, read when the looped student starts
if not BASE:
    raise SystemExit(f"{DEST}/base.txt (which Bit to distil) is not in the work repo yet: nothing to do until it is")
state = json.load(open(F["state"])) if os.path.exists(F["state"]) else {"base": BASE}
if state["base"] != BASE:
    raise SystemExit(f"{DEST} holds a run on {state['base']}, not {BASE}: give this run another DEST")


def save_state():
    json.dump(state, open(F["state"], "w"))


CUDA = torch.cuda.is_available()
NGPU = torch.cuda.device_count() if CUDA else 0
log("session start", "(smoke)" if SMOKE else "", f"base {BASE}, budget {BUDGET} h, N {N}, temp {TEMP}, lr {LR},",
    f"accum {ACCUM}, top {TOPK}, GPUs {NGPU}, disk free {free_gb(BIG):.0f} GB in {BIG}, {free_gb(WORK):.0f} GB in {WORK}")

# ---------------------------------------------------------------- Bit, its tokenizer, the prompts
if E("MODEL_DIR"):
    MD = E("MODEL_DIR")
else:
    MD = os.path.join(BIG, "hub", BASE)


def get_base():
    if not E("MODEL_DIR") and not os.path.exists(os.path.join(MD, "config.json")):
        snapshot_download(REPO, allow_patterns=[f"{BASE}/*"], local_dir=f"{BIG}/hub", token=TOK)


get_base()
tok = AutoTokenizer.from_pretrained(MD)
PROC = AutoProcessor.from_pretrained(MD) if VISION else None
END, THINK_END = tok.convert_tokens_to_ids("<|im_end|>"), tok.convert_tokens_to_ids("</think>")
ROWS = jsonl(fetch("prompts.jsonl", "PROMPTS"))
if SMOKE:
    ROWS = ROWS[:int(E("SMOKE_N", "24"))]


def chat_ids(msgs, template=None, think=False):
    p = tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=think,
                                **({"chat_template": template} if template else {}))
    return tok(p, add_special_tokens=False)["input_ids"]


P = [chat_ids(r["msgs"], think=r.get("think", False)) for r in ROWS]
log(f"{len(ROWS)} prompts:", {k: sum(r["kind"] == k for r in ROWS) for k in sorted({r["kind"] for r in ROWS})})


# ---------------------------------------------------------------- build: llama.cpp with CUDA + the scoring tool
CMAKE = """set(TARGET llama-teacher-score)
add_executable(${TARGET} teacher_score.cpp)
if(TARGET llama-common)
    target_link_libraries(${TARGET} PRIVATE llama-common llama ${CMAKE_THREAD_LIBS_INIT})
else()
    target_link_libraries(${TARGET} PRIVATE common llama ${CMAKE_THREAD_LIBS_INIT})
endif()
target_compile_features(${TARGET} PRIVATE cxx_std_17)
"""


def build():
    """(llama-server, llama-teacher-score, llama.cpp source folder)."""
    if E("LLAMA_BIN"):
        b = E("LLAMA_BIN")
        return f"{b}/llama-server", f"{b}/llama-teacher-score", E("LLAMA_SRC")
    src = os.path.join(BIG, "llama.cpp")
    if not os.path.isdir(os.path.join(src, ".git")):
        sh(["git", "clone", "-q", "--depth", "1", "-b", LLAMA_REF, "https://github.com/ggml-org/llama.cpp.git", src])
    commit = subprocess.check_output(["git", "-C", src, "log", "-1", "--format=%h %cd"]).decode().strip()
    log("llama.cpp", LLAMA_REF, commit)
    state["llama"] = commit
    tdir = os.path.join(src, "tools", "teacher-score")
    os.makedirs(tdir, exist_ok=True)
    shutil.copy(fetch("teacher_score.cpp", "TS_CPP"), os.path.join(tdir, "teacher_score.cpp"))
    open(os.path.join(tdir, "CMakeLists.txt"), "w").write(CMAKE)
    tl = os.path.join(src, "tools", "CMakeLists.txt")
    if "teacher-score" not in open(tl).read():
        open(tl, "a").write("\nadd_subdirectory(teacher-score)\n")
    out = os.path.join(src, "build", "bin")
    if not (os.path.exists(f"{out}/llama-server") and os.path.exists(f"{out}/llama-teacher-score")):
        env = dict(os.environ, PATH="/usr/local/cuda/bin:" + os.environ.get("PATH", ""))
        sh(["cmake", "-S", src, "-B", f"{src}/build", "-DGGML_CUDA=" + ("ON" if CUDA else "OFF"),
            # the GPU's own architecture: 75 on Kaggle's T4s, 80 on an A100
            "-DCMAKE_CUDA_ARCHITECTURES=" + ("%d%d" % torch.cuda.get_device_capability(0) if CUDA else "75"),
            "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=OFF", "-DLLAMA_OPENSSL=OFF", "-DLLAMA_CURL=OFF",
            "-DGGML_NATIVE=OFF",
            # Kaggle's CUDA 13 image has no libcuda stub, so CMake can't find CUDA::cuda_driver; without VMM ggml
            # doesn't need it
            "-DGGML_CUDA_NO_VMM=ON", "-DLLAMA_BUILD_TESTS=OFF", "-DLLAMA_BUILD_EXAMPLES=OFF"],
           logfile=f"{BIG}/cmake.log", env=env)
        sh(["cmake", "--build", f"{src}/build", "--target", "llama-server", "llama-teacher-score", "-j",
            str(os.cpu_count() or 4)], logfile=f"{BIG}/build.log", env=env)
    return f"{out}/llama-server", f"{out}/llama-teacher-score", src


# ---------------------------------------------------------------- sample: Bit answers, N per prompt
def post(port, path, body, timeout=3600):
    r = urllib.request.Request(f"http://127.0.0.1:{port}{path}", json.dumps(body).encode(),
                               {"Content-Type": "application/json"})
    with urllib.request.urlopen(r, timeout=timeout) as f:
        return json.load(f)


def start_server(binary, model, port, gpu, slots, extra=(), ctx=2304):
    """gpu: one GPU's number, or None for all of them (with extra's -sm layer)."""
    args = [binary, "-m", model, "--host", "127.0.0.1", "--port", str(port), "-np", str(slots), "-c",
            str(slots * ctx), "--no-webui"] + (["-ngl", "999"] if CUDA else ["-t", str(max(1, (os.cpu_count() or 4) // 2))])
    args += list(extra)
    env = dict(os.environ, CUDA_VISIBLE_DEVICES=str(gpu)) if CUDA and gpu is not None else None
    logf = f"{BIG}/server{port}.log"
    log("$", " ".join(args))
    proc = subprocess.Popen(args, stdout=open(logf, "w"), stderr=subprocess.STDOUT, env=env)
    for _ in range(600):
        if proc.poll() is not None:
            print(open(logf).read()[-4000:], flush=True)
            raise RuntimeError("llama-server exited")
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=5) as r:
                if r.status == 200:
                    return proc
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("llama-server did not become ready")


def sample(server_bin, src):
    done = {(r["i"], r["k"]) for r in jsonl(F["samples"])}
    todo = [(i, k) for i in range(len(ROWS)) for k in range(N) if (i, k) not in done]
    log(f"sample: {len(done)} answers already, {len(todo)} to go")
    if todo:
        gguf = os.path.join(BIG, "student-Q8_0.gguf")
        if not os.path.exists(gguf):
            sh(f"cd {src} && {sys.executable} convert_hf_to_gguf.py {MD} --outtype q8_0 --outfile {gguf}.tmp",
               logfile=f"{BIG}/convert.log")
            os.replace(gguf + ".tmp", gguf)
        slots = 2 if SMOKE else 16
        ports = [8100 + g for g in range(max(1, NGPU))]
        procs = [start_server(server_bin, gguf, p, g, slots) for g, p in enumerate(ports)]
        lock, out, n_done, t0 = threading.Lock(), open(F["samples"], "a"), [0], time.time()

        def one(job):
            if hours() > BUDGET - 0.4:
                return
            i, k = job
            r = post(ports[(i * N + k) % len(ports)], "/completion", {
                "prompt": P[i], "n_predict": ROWS[i]["max_tokens"], "temperature": TEMP, "top_k": 0, "top_p": 1.0,
                "min_p": 0.0, "seed": random.randrange(1 << 30), "return_tokens": True, "cache_prompt": True})
            ids, eos = list(r["tokens"]), r.get("stop_type") == "eos"
            if eos and (not ids or ids[-1] != END):
                ids.append(END)
            with lock:
                out.write(json.dumps({"i": i, "k": k, "kind": ROWS[i]["kind"], "ids": ids, "eos": eos}) + "\n")
                out.flush()
                n_done[0] += 1
                if n_done[0] % 200 == 0:
                    dt = time.time() - t0
                    log(f"sample: {n_done[0]}/{len(todo)}, {dt / n_done[0] * (len(todo) - n_done[0]) / 60:.0f} min left")

        with ThreadPoolExecutor(slots * len(ports)) as ex:
            list(ex.map(one, todo))
        out.close()
        for p in procs:
            p.terminate()
            p.wait()
        if hours() > BUDGET - 0.4:
            upload(["samples", "log"], "distill: samples (partial)")
            raise SystemExit("out of time while sampling: run the notebook again to carry on")
        os.remove(gguf)
    state["sampled"] = True
    save_state()
    upload(["samples", "state", "log"], "distill: samples")


def ordered_samples():
    """The scored answers, in the order of scores.bin: by prompt, then answer; empty answers left out."""
    s = [r for r in jsonl(F["samples"]) if r["ids"]]
    # by pairs first: answers 0-1 of every prompt (round 1's order), then 2-3, ...: a raised N appends to scores.bin
    return sorted(s, key=lambda r: (r["k"] // 2, r["i"], r["k"]))


# ---------------------------------------------------------------- score: the teacher reads every answer
def teacher_files():
    """The teacher GGUF's first shard: TEACHER, or a smaller quant if the disk is short."""
    if SMOKE:
        return E("SMOKE_TEACHER") or None
    files = {f.rfilename: f.size for f in api.model_info(TEACHER_REPO, files_metadata=True).siblings
             if f.rfilename.endswith(".gguf")}
    # BIG unless WORK's disk has more room (Kaggle keeps WORK as output, so the teacher is deleted after use)
    fr, d = max((free_gb(BIG), BIG), (free_gb(WORK) - 0.5, os.path.join(WORK, "teacher")))
    for q in QUANTS[QUANTS.index(TEACHER):]:
        shards = sorted(f for f in files if f.startswith(f"{q}/"))
        need = sum(files[f] for f in shards) / 1e9 + 3
        if shards and fr > need:
            log(f"teacher {q}: {need - 3:.1f} GB into {d} ({fr:.0f} GB free)")
            for f in shards:
                hf_hub_download(TEACHER_REPO, f, local_dir=d)
            return os.path.join(d, shards[0])
        log(f"teacher {q} needs {need:.0f} GB: not enough disk")
    raise SystemExit("no teacher quant fits on the disk")


# the teacher on both T4s, its n-gram table (per_layer_token_embd) read from disk as needed
TEACHER_ARGS = (["-sm", "layer"] if CUDA else []) + \
    ([] if SMOKE else ["--load-mode", "mmap", "--lazy-mode", "on", "-ot", "per_layer_token_embd=CPU"])


def teacher_template():
    return None if SMOKE else open(hf_hub_download("Qwen/Qwen4-35B-A3B", "tokenizer-compat/chat_template.jinja",
                                                   local_dir=f"{BIG}/qwen4")).read()


def score(score_bin):
    S = ordered_samples()
    tmpl = teacher_template()
    TP = {}
    seqs = os.path.join(BIG, "seqs.bin")
    with open(seqs, "wb") as f:
        f.write(struct.pack("<i", len(S)))
        for r in S:
            if r["i"] not in TP:
                TP[r["i"]] = chat_ids(ROWS[r["i"]]["msgs"], tmpl, think=ROWS[r["i"]].get("think", False))
            ids = TP[r["i"]] + r["ids"]
            f.write(struct.pack("<ii", len(ids), len(TP[r["i"]])))
            f.write(struct.pack(f"<{len(ids)}i", *ids))
    longest = max(len(TP[r["i"]]) + len(r["ids"]) for r in S)
    if os.path.exists(F["scores"]):          # N raised since these scores: keep them (the first answers), score the rest
        with open(F["scores"], "r+b") as f:
            hn, hk = struct.unpack("<ii", f.read(8))
            if hk == TOPK and hn < len(S):
                f.seek(0)
                f.write(struct.pack("<i", len(S)))
                log(f"score: {hn} answers scored before, {len(S) - hn} new")
    log(f"score: {len(S)} answers, {sum(len(r['ids']) for r in S)} answer tokens, longest sequence {longest}")
    model = teacher_files() or os.path.join(BIG, "student-Q8_0.gguf")
    if SMOKE and not os.path.exists(model):
        sh(f"cd {E('LLAMA_SRC')} && {sys.executable} convert_hf_to_gguf.py {MD} --outtype q8_0 --outfile {model}",
           logfile=f"{BIG}/convert.log")
    args = [score_bin, "-m", model, "-c", str(longest + 16), "-b", str(longest + 16), "-ub", "512",
            "-t", str(os.cpu_count() or 4)]
    args += (["-ngl", "999"] if CUDA else []) + TEACHER_ARGS
    env = dict(os.environ, TS_IN=seqs, TS_OUT=F["scores"], TS_K=str(TOPK))
    logf = os.path.join(BIG, "score.log")
    log("$", " ".join(args))
    proc = subprocess.Popen(args, stdout=open(logf, "w"), stderr=subprocess.STDOUT, env=env)
    last_up, last_line = time.time(), ""
    while proc.poll() is None:
        time.sleep(30)
        lines = [x for x in open(logf, errors="replace").read().splitlines() if x.startswith("teacher_score:")]
        if lines and lines[-1] != last_line:
            last_line = lines[-1]
            log(last_line)
        if time.time() - last_up > 1800:
            upload(["scores", "log"], "distill: teacher scores (partial)")
            last_up = time.time()
        if hours() > BUDGET - 0.4:
            proc.terminate()
            proc.wait()
            upload(["scores", "log"], "distill: teacher scores (partial)")
            raise SystemExit("out of time while scoring: run the notebook again to carry on")
    if proc.returncode:
        print(open(logf, errors="replace").read()[-6000:], flush=True)
        raise RuntimeError(f"teacher scoring failed ({proc.returncode})")
    log([x for x in open(logf, errors="replace").read().splitlines() if "model" in x.lower() and "type" in x.lower()][:3])
    if not SMOKE and not (VISION and not state.get("vteached")):
        shutil.rmtree(os.path.dirname(model), ignore_errors=True)        # the quant's own folder: room to train
    state["scored"] = True
    save_state()
    upload(["scores", "state", "log"], "distill: teacher scores")


# ---------------------------------------------------------------- vision: the teacher answers the picture prompts
IMG = "<|vision_start|><|image_pad|><|vision_end|>"     # how both chat templates write a picture


def vision_rows():
    return jsonl(fetch("vision.jsonl", "VISION_FILE"))[:VISION]


def pic_msgs(q):
    return [{"role": "user", "content": [{"type": "image"}, {"type": "text", "text": q}]}]


def vteach(server_bin):
    """The teacher sees each picture (its own vision projector) and answers; at every token of its answer it gives
    its DISTILL_TOPK most likely tokens (llama-server's n_probs: from the raw logits, before sampling). Bit then learns
    from these answers: off-policy for pictures, since scoring Bit's own picture answers would need the pictures in
    teacher_score.cpp."""
    V = vision_rows()
    done = {r["n"] for r in jsonl(F["vteach"])}
    todo = [n for n in range(len(V)) if n not in done]
    log(f"vision: {len(done)} pictures answered already, {len(todo)} to go")
    if todo:
        model = teacher_files() or os.path.join(BIG, "student-Q8_0.gguf")
        mm = E("SMOKE_TEACHER_MMPROJ") if SMOKE else \
            hf_hub_download(TEACHER_REPO, "mmproj-F16.gguf", local_dir=os.path.dirname(model))
        tmpl = teacher_template()
        slots, port = 2 if SMOKE else 8, 8200
        proc = start_server(server_bin, model, port, None, slots, ["--mmproj", mm] + TEACHER_ARGS, ctx=4096)
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/props", timeout=60) as f:
            marker = json.load(f).get("media_marker", "<__media__>")     # the server's own (random) picture marker
        lock, out, n_done, t0 = threading.Lock(), open(F["vteach"], "a"), [0], time.time()

        def one(n):
            if hours() > BUDGET - 0.4:
                return
            v = V[n]
            text = tok.apply_chat_template(pic_msgs(v["q"]), tokenize=False, add_generation_prompt=True,
                                           enable_thinking=False, **({"chat_template": tmpl} if tmpl else {}))
            assert text.count(IMG) == 1, text[:300]
            r = post(port, "/completion", {
                "prompt": {"prompt_string": text.replace(IMG, marker), "multimodal_data": [v["img"]]},
                "n_predict": v["max_tokens"], "temperature": 0, "n_probs": TOPK, "cache_prompt": False})
            pr = r.get("completion_probabilities") or []
            ids = [x["id"] for x in pr]
            if not ids or THINK_END in ids:
                return
            rec = {"n": n, "ids": ids, "eos": r.get("stop_type") == "eos", "lp": [x["logprob"] for x in pr],
                   "tid": [[t["id"] for t in x["top_logprobs"]][:TOPK] for x in pr],
                   "tlp": [[t["logprob"] for t in x["top_logprobs"]][:TOPK] for x in pr]}
            if any(len(t) < TOPK for t in rec["tid"]):
                return
            with lock:
                out.write(json.dumps(rec) + "\n")
                out.flush()
                n_done[0] += 1
                if n_done[0] % 100 == 0:
                    dt = time.time() - t0
                    log(f"vision: {n_done[0]}/{len(todo)}, {dt / n_done[0] * (len(todo) - n_done[0]) / 60:.0f} min left")

        with ThreadPoolExecutor(slots) as ex:
            list(ex.map(one, todo))
        out.close()
        proc.terminate()
        proc.wait()
        if hours() > BUDGET - 0.4:
            upload(["vteach", "log"], "distill: picture answers (partial)")
            raise SystemExit("out of time while the teacher answered pictures: run the notebook again to carry on")
        if not SMOKE:
            shutil.rmtree(os.path.dirname(model), ignore_errors=True)
    state["vteached"] = True
    save_state()
    upload(["vteach", "state", "log"], "distill: picture answers")


def load_vision():
    """The teacher's picture answers as training examples: Bit's own prompt for the picture (its processor's picture
    tokens) and the teacher's answer, with the teacher's top tokens at each of its tokens."""
    from PIL import Image
    import base64
    import io
    V, out = vision_rows(), []
    for r in jsonl(F["vteach"]):
        v = V[r["n"]]
        img = Image.open(io.BytesIO(base64.b64decode(v["img"]))).convert("RGB")
        text = PROC.apply_chat_template(pic_msgs(v["q"]), tokenize=False, add_generation_prompt=True,
                                        enable_thinking=False)
        p = PROC(text=[text], images=[img], return_tensors="pt")["input_ids"][0].tolist()
        a = list(r["ids"]) + ([] if r["ids"][-1] == END else [END] if r["eos"] else [])
        m = len(r["ids"])
        lp, tid, tlp = (np.zeros(len(a), np.float32), np.zeros((len(a), TOPK), np.int32),
                        np.full((len(a), TOPK), -30.0, np.float32))
        lp[:m], tid[:m], tlp[:m] = r["lp"], r["tid"], r["tlp"]
        w = np.ones(len(a), np.float32)
        w[m:] = 0                                        # an end token the server gave no numbers for
        out.append({"kind": "vision:" + v["src"], "p": p, "a": a, "lp": lp, "w": w, "think": False, "tid": tid,
                    "tlp": tlp, "img": img, "text": text})
    return out


# ---------------------------------------------------------------- train: Bit towards the teacher, token by token
def load_scored():
    S = ordered_samples()
    raw = open(F["scores"], "rb").read()
    n, k = struct.unpack_from("<ii", raw, 0)
    assert n == len(S) and k == TOPK, (n, len(S), k, TOPK)
    arr = np.frombuffer(raw, dtype=np.float32, offset=8)
    ex, pos = [], 0
    for r in S:
        m = len(r["ids"])
        rec = arr[pos:pos + m * (1 + 2 * k)].reshape(m, 1 + 2 * k)
        pos += m * (1 + 2 * k)
        w = np.ones(m, dtype=np.float32)               # the loss weight per answer token
        for j in np.nonzero(np.array(r["ids"]) == THINK_END)[0]:
            w[max(0, j - 1)] = 0                        # the layouts differ around "</think>": see the top
            if j + 1 < m:
                w[j + 1] = 0
        if KEEP_STOP == "0" and r["ids"][-1] == END:
            w[-1] = 0     # Bit's own stop: the teacher always wants more there, which doubled answer lengths
        ex.append({"kind": r["kind"], "p": P[r["i"]], "a": r["ids"], "lp": rec[:, 0].copy(), "w": w,
                   "think": ROWS[r["i"]].get("think", False),
                   "tid": rec[:, 1:1 + k].copy().view(np.int32), "tlp": rec[:, 1 + k:].copy()})
    assert pos == arr.size, (pos, arr.size)
    return ex


def agreement(ex):
    """Before training: how often Bit's token is the teacher's first choice, and the teacher's mean log-prob of it."""
    out = {}
    for kind in sorted({e["kind"] for e in ex}) + ["all"]:
        es = [e for e in ex if kind in ("all", e["kind"])]
        top1 = sum(int((e["tid"][:, 0] == np.array(e["a"])).sum()) for e in es)
        ntok = sum(len(e["a"]) for e in es)
        out[kind] = {"answers": len(es), "tokens": ntok, "mean_len": round(ntok / max(1, len(es)), 1),
                     "teacher_top1": round(top1 / max(1, ntok), 4),
                     "teacher_lp": round(float(sum(e["lp"].sum() for e in es)) / max(1, ntok), 4),
                     "ended": round(sum(e["a"][-1] == END for e in es) / max(1, len(es)), 3)}
    return out


class LoRA:
    def __init__(self, lin, a, b):
        self.a, self.b = torch.nn.Parameter(a), torch.nn.Parameter(b)
        fwd = lin.forward

        def f(x):
            y = fwd(x)
            return y + (ALPHA / RANK * ((x.to(self.a.dtype) @ self.a.t()) @ self.b.t())).to(y.dtype)
        lin.forward = f


HALF = torch.float16 if CUDA else torch.float32


def build_student(device):
    m = AutoModelForImageTextToText.from_pretrained(MD, dtype=torch.bfloat16 if CUDA else torch.float32,
                                                     use_kernels=False)
    if not VISION:
        m.model.visual = None                 # text only; with pictures the tower is on, but never trained
    for p in m.parameters():
        p.requires_grad_(False)
    for x in m.modules():                     # linears and embeddings in fp16, everything else (norms, ...) in fp32
        if isinstance(x, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)):
            x.to(HALF)
        else:
            for t in list(x.parameters(recurse=False)) + list(x.buffers(recurse=False)):
                if t.is_floating_point() and t.dtype != torch.float32:
                    t.data = t.data.float()
    m.to(device)
    m.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    m.config.use_cache = False
    m.train()
    return m


def new_lora(m):
    """A fresh LoRA for every attention, linear-attention and MLP projection: PEFT's default (kaiming-uniform A,
    zero B), so training starts from Bit exactly."""
    g, out = torch.Generator().manual_seed(0), {}
    for name, x in m.model.language_model.named_modules():
        if isinstance(x, torch.nn.Linear) and name.split(".")[-1] in TARGETS and ".layers." in f".{name}":
            n = f"model.language_model.{name}"
            bound = 1 / math.sqrt(x.in_features)
            out[n + ".lora_a"] = (torch.rand(RANK, x.in_features, generator=g) * 2 - 1) * bound
            out[n + ".lora_b"] = torch.zeros(x.out_features, RANK)
    return out


def rkl(logits, tid, tlp):
    """Per token: KL(Bit || teacher) over the teacher's top tokens plus one bucket for everything else. A teacher
    token outside Bit's vocabulary counts in the teacher's bucket."""
    lps = torch.log_softmax(logits.float(), -1)
    ok = (tid < lps.shape[1]).float()
    s = lps.gather(1, tid.clamp(max=lps.shape[1] - 1))
    ps, pt = s.exp() * ok, tlp.exp() * ok
    rest_s = (1 - ps.sum(1)).clamp_min(1e-6)
    rest_t = (1 - pt.sum(1)).clamp_min(1e-6)
    return (ps * (s - tlp) * ok).sum(1) + rest_s * (rest_s.log() - rest_t.log())


def loop_order(n, spec):
    """The layer order for spec "a-bxR": layers a..b run R times in a row, the rest once."""
    a, b = map(int, spec.split("x")[0].split("-"))
    r = int(spec.split("x")[1])
    assert 0 <= a <= b < n and r >= 1, spec
    return list(range(b + 1)) + list(range(a, b + 1)) * (r - 1) + list(range(b + 1, n))


def apply_loop(m, spec):
    """Run a block of Bit's layers again: the same layer objects, so the same weights (and LoRAs), each pass."""
    lm = m.model.language_model
    c = lm.config
    order = loop_order(c.num_hidden_layers, spec)
    types = list(c.layer_types)
    lm.layers = torch.nn.ModuleList([lm.layers[j] for j in order])
    c.num_hidden_layers, c.layer_types = len(order), [types[j] for j in order]
    return order


def _piece(head, h, tid, tlp, w):
    return (rkl(head(h), tid, tlp) * w).sum()


def answer_kl(m, e, d):
    """The weighted KL summed over the answer's tokens. The logits are made CHUNK tokens at a time and made again for
    the backward pass, so a long thought (248k-token vocabulary) never holds them all at once."""
    ids = torch.tensor([e["p"] + e["a"]], device=d)
    n_p = len(e["p"])
    pic = {}
    if "img" in e:                            # the picture again (its pixels aren't kept: 10 MB a picture)
        x = PROC(text=[e["text"]], images=[e["img"]], return_tensors="pt")
        pic = {"pixel_values": x["pixel_values"].to(d, HALF), "image_grid_thw": x["image_grid_thw"].to(d)}
        if "mm_token_type_ids" in x:          # which tokens are the picture's (for M-RoPE); the answer's are text
            t = x["mm_token_type_ids"][0].tolist()
            assert len(t) == n_p, (len(t), n_p)
            pic["mm_token_type_ids"] = torch.tensor([t + [0] * len(e["a"])], device=d)
    with torch.autocast(d.type, dtype=HALF, enabled=CUDA):
        h = m.model(input_ids=ids, **pic).last_hidden_state[0, n_p - 1:-1]   # the positions that predict the answer
        tid, tlp = torch.from_numpy(e["tid"]).long().to(d), torch.from_numpy(e["tlp"]).to(d)
        w = torch.from_numpy(e["w"]).to(d)
        total = 0
        for s in range(0, h.shape[0], CHUNK):
            sl = slice(s, s + CHUNK)
            total = total + torch.utils.checkpoint.checkpoint(_piece, m.lm_head, h[sl], tid[sl], tlp[sl], w[sl],
                                                              use_reentrant=False)
    return total


ARMS = {"plain": ("lora", "opt"), "loop": ("lora_loop", "opt_loop")}


def train(arm):
    fk, ok_ = ARMS[arm]
    st = state.setdefault(arm, {"step": 0})
    if st.get("done"):
        log(f"{arm}: done already")
        return
    spec = None
    if arm == "loop":                         # read now, so it can be set while the run is going; kept once started
        spec = st.get("spec") or setting("loop.txt", LOOP)
        if spec == "off":
            log("loop: off (DEST/loop.txt)")
            return
        st["spec"] = spec
    ex = [e for e in load_scored() if len(e["p"]) + len(e["a"]) <= (MAXLEN_THINK if e["think"] else MAXLEN)]
    if VISION:
        vx = [e for e in load_vision() if len(e["p"]) + len(e["a"]) <= MAXLEN_THINK]
        log(f"{arm}: + {len(vx)} picture answers from the teacher")
    if "agreement" not in state:
        state["agreement"] = agreement(ex)
        save_state()
        json.dump({"before": state["agreement"]}, open(F["stats"], "w"), indent=1)
    log("before training:", json.dumps(state["agreement"]["all"]))
    for kind, v in state["agreement"].items():
        log(f"  {kind:10s}", v)
    if VISION:
        ex += vx
    devs = [torch.device(f"cuda:{g}") for g in range(min(2, NGPU))] or [torch.device("cpu")]
    models = [build_student(d) for d in devs]
    for d in devs:        # load torch's CUDA linalg library here: first calls from two GPU threads at once race
        torch.linalg.solve_triangular(torch.eye(4, device=d), torch.ones(4, 2, device=d), upper=False, unitriangular=True)
    src = setting(f"init_{arm}.txt", "")     # a LoRA in the work repo to start from (an earlier round's), else new
    if os.path.exists(F[fk]):
        init = load_file(F[fk])
    elif src:
        init = load_file(hf_hub_download(REPO, src, token=TOK, local_dir=f"{BIG}/init"))
        log(f"{arm}: starting from {src}")
    else:
        init = new_lora(models[0])
    names = sorted(k[:-len(".lora_a")] for k in init if k.endswith(".lora_a"))
    reps = [(m, {n: LoRA(m.get_submodule(n), init[n + ".lora_a"].float().to(d), init[n + ".lora_b"].float().to(d))
                 for n in names}) for m, d in zip(models, devs)]
    if spec:                                  # after the LoRAs, which keep the layers' own names
        order = [apply_loop(m, spec) for m in models][0]
        log(f"{arm}: layers {spec}, {len(order)} layer passes from {len(set(order))} layers")
    params = [[p for l in ls.values() for p in (l.a, l.b)] for _, ls in reps]
    log(f"{arm}: {len(reps[0][1])} LoRA modules, {sum(p.numel() for p in params[0]) / 1e6:.1f} M trainable, on",
        ", ".join(str(d) for d in devs), f", step {st['step']}")
    opt = torch.optim.AdamW(params[0], lr=LR, weight_decay=0.0, betas=(0.9, 0.99))
    if os.path.exists(F[ok_]) and os.path.exists(F[fk]):
        opt.load_state_dict(torch.load(F[ok_], map_location=devs[0]))
    rng, order = random.Random(100), []
    while not order or len(order) < STEPS * ACCUM:          # STEPS past one pass: a new shuffle for each pass
        o = list(range(len(ex)))
        rng.shuffle(o)
        order += o
    total = st["total"] = STEPS or len(order) // ACCUM
    warm, scale = max(1, total // 20), float(st.get("scale", 1024.0))

    def save(step, path=F[fk]):
        out = {}
        for n, l in reps[0][1].items():
            out[n + ".lora_a"], out[n + ".lora_b"] = l.a.detach().cpu().contiguous(), l.b.detach().cpu().contiguous()
        meta = {"rank": str(RANK), "alpha": str(ALPHA)} | ({"loop": spec} if spec else {})
        save_file(out, path + ".tmp", metadata=meta)
        os.replace(path + ".tmp", path)
        if path == F[fk]:
            torch.save(opt.state_dict(), F[ok_])
            st["step"], st["scale"] = step, scale
            save_state()

    def run(r, items, ntok, out):
        m, _ = reps[r]
        kl_sum = 0.0
        for e in items:
            kl = answer_kl(m, e, devs[r])
            (kl * scale / ntok).backward()
            kl_sum += kl.item()
        out[r] = kl_sum

    step, t0, t_up = st["step"], time.time(), time.time()
    step0 = step
    while step < total:
        if hours() > BUDGET - 0.3:
            save(step)
            upload([fk, ok_, "state", "log"], f"distill: {arm} step {step} (out of time)")
            raise SystemExit("out of time while training: run the notebook again to carry on")
        lr = LR * min(1.0, (step + 1) / warm) * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * step / total)))
        for g in opt.param_groups:
            g["lr"] = lr
        batch = [ex[i] for i in order[step * ACCUM:(step + 1) * ACCUM]]
        ntok = max(1.0, float(sum(e["w"].sum() for e in batch)))
        parts = [[] for _ in reps]
        load = [0] * len(reps)
        for e in sorted(batch, key=lambda e: -len(e["p"]) - len(e["a"])):     # balance tokens across the GPUs
            r = load.index(min(load))
            parts[r].append(e)
            load[r] += len(e["p"]) + len(e["a"])
        out = [0.0] * len(reps)
        th = [threading.Thread(target=run, args=(r, parts[r], ntok, out)) for r in range(1, len(reps))]
        for t in th:
            t.start()
        run(0, parts[0], ntok, out)
        for t in th:
            t.join()
        for r in range(1, len(reps)):                                       # sum the gradients on GPU 0
            for p0, pr in zip(params[0], params[r]):
                if pr.grad is not None:
                    p0.grad += pr.grad.to(p0.device)
                    pr.grad = None
        for p in params[0]:
            p.grad /= scale
        gn = torch.nn.utils.clip_grad_norm_(params[0], 1.0)
        if not torch.isfinite(gn):
            scale /= 2
            opt.zero_grad(set_to_none=True)
            log(f"{arm} step {step + 1}: overflow, loss scale now {scale:g}")
            continue
        opt.step()
        opt.zero_grad(set_to_none=True)
        for r in range(1, len(reps)):                                       # GPU 1's copy follows
            with torch.no_grad():
                for p0, pr in zip(params[0], params[r]):
                    pr.copy_(p0.to(pr.device))
        step += 1
        if step % 200 == 0 and scale < 65536:
            scale *= 2
        dt = (time.time() - t0) / (step - step0) if step > step0 else 0      # st["step"] moves at each save
        log(f"{arm} step {step}/{total} kl {sum(out) / ntok:.5f} grad {gn:.3g} lr {lr:.2e} | {dt:.1f} s/step,"
            f" {(total - step) * dt / 60:.0f} min left")
        if arm == "plain" and step == total // 2:
            save(step, F["half"])
            upload(["half"], f"distill: half way (step {step})")
        if step % SAVE == 0 or step == total:
            save(step)
            if time.time() - t_up > UPLOAD_S or step == total:
                upload([fk, ok_, "state", "log"], f"distill: {arm} step {step}")
                t_up = time.time()
    st["done"] = True
    save_state()
    stats = json.load(open(F["stats"])) if os.path.exists(F["stats"]) else {}
    stats.setdefault("train", {})[arm] = {"steps": total, "sequences": len(ex), "lr": LR, "accum": ACCUM, "top": TOPK,
                                          "loop": spec}
    json.dump(stats, open(F["stats"], "w"), indent=1)
    upload([fk] + (["half"] if arm == "plain" else []) + ["state", "stats", "log"], f"distill: {arm} done")
    log(f"{arm} done: merge {os.path.basename(F[fk])} (rank 16, alpha 32) into", BASE, "at 1.0",
        f"(then run layers {spec})" if spec else "")


# ---------------------------------------------------------------- the run
arms = [a for a in ARMS if a in RUN]
if all(state.get(a, {}).get("done") for a in arms):
    log("already done:", DEST)
else:
    bins = None
    if not state.get("scored"):
        bins = server_bin, score_bin, src = build()
        if not state.get("sampled"):
            sample(server_bin, src)
        if not E("MODEL_DIR"):
            shutil.rmtree(MD, ignore_errors=True)            # room for the teacher; downloaded again to train
        score(score_bin)
    if VISION and not state.get("vteached"):
        vteach((bins or build())[0])
    get_base()
    for a in arms:
        train(a)
        gc.collect()                                         # the last student's memory, before the next
        if CUDA:
            torch.cuda.empty_cache()
    log("DISTILL DONE:", ", ".join(f"{a}: {os.path.basename(F[ARMS[a][0]])}" for a in arms if state[a].get("done")))
