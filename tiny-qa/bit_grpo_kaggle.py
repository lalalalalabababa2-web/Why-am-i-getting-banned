"""Bit 2B Liquid: GRPO, reinforcement learning on answers that can be checked, for a Kaggle GPU notebook (T4 x2,
sessions of up to 12 h; run it again to continue where the last session stopped).

Starts from v2.1 (model6 + rounds/r7/lora.safetensors + rounds/r14/lora_half.safetensors from the private work repo)
and trains one new LoRA. Each step takes a few prompts, samples GROUP answers to each, scores every answer with a
checker, and pushes the model towards the answers that scored above their group's average (REINFORCE with the
group mean as baseline, as in GRPO) while a KL term keeps it close to v2.1. Groups where every answer scored the
same teach nothing and are skipped.

Tasks and checkers (training splits only, never a test question):
  maths     GSM8K train; 1 if the last number in the reply is the answer
  code      MBPP train/validation/prompt (not test); the share of its asserts the reply's code passes, run in a
            sandboxed subprocess (2 GB, 10 s CPU)
  apps      APPS train (not test), introductory call-based problems (rounds/grpo/apps_intro.json, built by
            apps_build.py: HumanEval look-alikes dropped); the share of its tests (up to 8) the reply's code passes
  claims    "..., right?": round 13's fact claims plus claims built from the choice questions, half true and half
            false; 1 for the right yes/no (a false claim needs "No" first, plus the right answer for full marks)
  choice    ARC, OpenBookQA, SciQ, WinoGrande, HellaSwag train; 1 for the right letter
  pushback  the user says the model's last answer is wrong; 1 for ending on the right option (hold when it was
            right, accept when it was wrong). Session 1 only: it scored 0.97 there, so it no longer teaches anything.
  facts     Natural Questions (open) train, short answers; 1 if one of the accepted answers is in a reply of at
            most 30 words, 0.2 (GRPO_ABSTAIN) for a plain "I don't know", 0 for a wrong answer. Every group that has
            no "I don't know" of its own gets one in place of its last answer, so its advantage says whether to
            guess (up where the model's guesses are mostly wrong, down where they are mostly right). Up to 5,000
            of its questions become extra claims instead (a false one uses the answer to another question that
            starts with the same word: who, when, where, ...)
  grammar   CoEdIT train, grammar fixes; 1 for the reference correction, else the share of the way from the
            original to it (chrF gain), so copying the original or rewriting it scores 0; in training a near miss
            counts 0.8 of that (GRPO_GEC_NEAR), so the exact fix stands out
  translate Tatoeba train, English to and from Spanish, French, German, Portuguese, Italian, Russian, Chinese and
            Japanese; chrF against the best of the sentence's reference translations
Training claims that mention anything from the 44 held-out claims (spiders, kidneys, Venus, ...) are dropped, and
any training sentence that appears in a check set below is dropped.

Each session: v2.1 is checked once (the first session) on the same machine, then training runs until about an hour
is left, then the trained LoRA is checked (44 claims, GSM8K test first 150 without thinking, HumanEval 164,
Natural Questions dev first 200, CoEdIT validation grammar first 200, Tatoeba dev 12 each way per language) at full
and half strength. A session that finds v2.1 unchecked on a newer check runs just that check on v2.1 first. Everything goes to DEST in the private work repo: lora_grpo.safetensors (rank 16, alpha 32),
opt.pt, state.json, results.json, grpo.log. A new session downloads them and carries on.

Env: BUDGET_H (11.3), WORK (/kaggle/working), DEST (rounds/grpo), MODEL_DIR (a v2.1 folder: skips the download),
HF_TOKEN (the Kaggle secret is read automatically), NO_UPLOAD=1, SMOKE=1 (a tiny dry run), GRPO_LR (3e-5),
GRPO_GROUP (8 answers per prompt), GRPO_KL (0.04), GRPO_TEMP (0.9), GRPO_MB (4 sequences per training pass),
DTYPE (fp32 to skip fp16), GPUS (1 to use one GPU), GRPO_MIX (prompts per step by kind, "maths:1,code:2,...").
A file DEST/budget_h.txt in the work repo (one number) replaces BUDGET_H: the GPU quota left this week, set without
touching the notebook.

Bit 4B (Qwen3.5-4B, abliterated, with its identity): GRPO_BASE=bit4b/base starts from that folder of the work repo
instead of v2.1 (results.json calls it "base", or GRPO_REF), GRPO_CLAIMS_THINK=0 asks the claims with thinking off
(Qwen3.5 thinks at length; 160 tokens would rarely reach an answer), DEST=bit4b/grpo, GRPO_MB=2, GRPO_CHECK_H=2 (its checks take longer: two hours kept for them).
GRPO_BREVITY (0.3 from a GRPO_BASE, else 0): a right answer's reward shrinks by up to that much with its length (all of
it at the kind's token limit), so of two right answers the shorter one wins; wrong answers stay at 0. Only for the
kinds in GRPO_BREVITY_KINDS (claims, choice, pushback, facts, grammar, translate): maths and code keep their working.

A round on Bit 4B 1216 (DEST=bit4b/rl4) adds, all off unless set:
  GRPO_MIX kinds "hard" (MATH train, levels 1-4, number answers) and "picture" (GRPO_PICTURES, a file in the work repo
            built by bit_rl_pictures.py: multiple choice and short answers; its "dev" rows are the picture check)
  GRPO_FREE "maths:160,code:220,...": for these kinds the length term starts past that many tokens, so a right answer
            of Bit's usual length keeps full marks and only a longer one loses some
  GRPO_IDK_ADD=0: no "I don't know." is put into the facts groups (with it, a CPU round came to abstain on nearly
            everything; 1216 already says it on its own, so its own samples carry the reward)
  GRPO_QUICK=1: a short run (about 2 h). Instead of the full checks, which take most of an hour, 1216 and the trained
            LoRA get 60 GSM8K test questions and 48 held-out pictures; results.json names them <tag>_quick, so a later
            full session still runs its own full check of 1216
  GRPO_DUMP=FILE: write the training tasks to FILE and stop (for the overlap check against the tests)
Both T4s sample, train (gradients summed on the first) and answer the checks. BIG: the folder for downloads (WORK).
"""
import base64, faulthandler, io, json, math, os, random, re, subprocess, sys, tempfile, threading, time, traceback, uuid, zlib
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor

T0 = time.time()
SMOKE = os.environ.get("SMOKE") == "1"
B = float(os.environ.get("BUDGET_H", "0.3" if SMOKE else "11.3"))
WORK = os.environ.get("WORK", "/kaggle/working")
BIG = os.environ.get("BIG", WORK)
os.makedirs(WORK, exist_ok=True)
REPO, DEST = "Jaydonpalmer/bit-2b-liquid-work", os.environ.get("DEST", "rounds/grpo")
NO_UPLOAD = os.environ.get("NO_UPLOAD") == "1"
try:
    from kaggle_secrets import UserSecretsClient
    os.environ.setdefault("HF_TOKEN", UserSecretsClient().get_secret("HF_TOKEN"))
except Exception:
    pass
TOK = os.environ.get("HF_TOKEN")
N = (lambda big, small: small if SMOKE else big)
E = lambda k, d: os.environ.get("GRPO_" + k, d)     # settings: GRPO_LR, GRPO_GROUP, GRPO_KL, GRPO_TEMP, GRPO_MB
BASE_DIR = E("BASE", "")       # a model folder in the work repo to start from instead of v2.1 (Bit 4B: bit4b/base)
REF = E("REF", "base" if BASE_DIR else "v2.1")      # the starting model's name in results.json
QUICK = E("QUICK", "0") == "1"                        # a short run: small checks, so most of it is training
CLAIMS_THINK = E("CLAIMS_THINK", "1") == "1"        # claims with thinking on (Bit 2B Liquid) or off (Bit 4B)
LR, GROUP, KL = float(E("LR", "3e-5")), int(E("GROUP", N(8, 2))), float(E("KL", "0.04"))
TEMP, MB = float(E("TEMP", "0.9")), int(E("MB", "4"))
BREVITY = float(E("BREVITY", "0.3" if BASE_DIR else "0"))   # Qwen3.5 rambles: shorter right answers score higher
# not for maths and code: there the working is what gets the answer right (Bit 4B after session 1, told to be
# brief, wrote 52 tokens on GSM8K and fell from 80% to 65%)
GEC_NEAR = float(E("GEC_NEAR", "0.8"))       # grammar: a near miss's share of its score (exact fixes fell 9 to 7)
BREVITY_KINDS = set(E("BREVITY_KINDS", "claims,choice,pushback,facts,grammar,translate").split(","))
# facts: the reward for "I don't know" (right 1, wrong 0; 0 turns it off). 0.2, not higher: it only pays to abstain
# where a guess is right less than 1 time in 5, so answers the model does know aren't given up
ABSTAIN_R = float(E("ABSTAIN", "0.2"))
IDK_ADD = E("IDK_ADD", "1") == "1"
FREE = {k: int(v) for k, v in (x.split(":") for x in E("FREE", "").split(",") if x)}
# prompts per step, by kind (GRPO_MIX="maths:2,code:2,..." to change it). Bit 4B steps 1-274 were maths 2, code 1,
# apps 2, claims 2, choice 1, facts 1, grammar 1, translate 1. From step 275 no kind weighs less than before (every
# check should go up, none down), and the ones furthest from where they could be weigh more: code (HumanEval 127 of
# 164, Qwen3.5-4B gets 131), facts (now with "I don't know") and grammar (exact fixes fell from 9 to 7).
# Bit 2B Liquid session 1 (steps 1-628) was maths 2, code 2, claims 2, choice 1, pushback 1, at lr 2e-5.
_MIX = E("MIX", "maths:2,code:2,apps:2,claims:2,choice:1,facts:2,grammar:2,translate:1")
MIX = ({k: int(v) for k, v in (x.split(":") for x in _MIX.split(","))} if not SMOKE else
       dict.fromkeys(("maths", "code", "apps", "claims", "choice", "pushback", "facts", "grammar", "translate") +
                     (("hard", "picture") if "picture" in _MIX else ()), 1))
PICS = "picture" in MIX
MAXNEW = {"maths": N(int(E("MATHS_MAX", "400")), 40), "code": N(512, 64), "apps": N(512, 64), "claims": N(160, 24), "choice": N(96, 16),
          "pushback": N(96, 16), "facts": N(96, 16), "grammar": N(160, 32), "translate": N(96, 24),
          "hard": N(512, 40), "picture": N(48, 16)}
THINK = dict.fromkeys(MAXNEW, False) | {"claims": CLAIMS_THINK}

os.environ.setdefault("USE_HUB_KERNELS", "NO")      # the hub fla kernel breaks on Kaggle's Triton; torch path instead
os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")   # less fragmentation on a 15 GB T4
import torch
import torch.utils.checkpoint
import pyarrow.parquet as pq
from huggingface_hub import HfApi, CommitOperationAdd, hf_hub_download, snapshot_download
from safetensors import safe_open
from safetensors.torch import load_file, save_file
from transformers import AutoProcessor, AutoTokenizer, AutoModelForImageTextToText

api = HfApi(token=TOK)
F = {k: os.path.join(WORK, v) for k, v in dict(lora="lora_grpo.safetensors", opt="opt.pt", state="state.json",
                                                results="results.json", log="grpo.log").items()}

# ---------------------------------------------------------------- carry on from the last session
if not NO_UPLOAD and not os.path.exists(F["state"]):
    for k in ("lora", "opt", "state", "results", "log"):
        try:
            p = hf_hub_download(REPO, f"{DEST}/{os.path.basename(F[k])}", token=TOK, local_dir=f"{WORK}/prev")
            os.replace(p, F[k])
        except Exception:
            pass
LOGF = open(F["log"], "a")
try:                    # the GPU quota left this week, set from outside: DEST/budget_h.txt in the work repo wins
    B = float(open(hf_hub_download(REPO, f"{DEST}/budget_h.txt", token=TOK, local_dir=f"{WORK}/prev")).read())
except Exception:
    pass


def log(*a):
    s = f"[{(time.time() - T0) / 3600:5.2f} h] " + " ".join(str(x) for x in a)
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
    try:            # free this folder's replaced versions: the private storage quota counts every version
        live = {f.lfs.sha256 for f in api.list_repo_tree(REPO, recursive=True) if getattr(f, "lfs", None)}
        old = [f for f in api.list_lfs_files(REPO) if f.filename.startswith(DEST + "/") and f.file_oid not in live]
        if old:
            api.permanently_delete_lfs_files(REPO, old)
    except Exception as e:
        log("replaced versions not freed:", type(e).__name__, str(e)[:200])


# The log goes up after a minute (so a run that never started can be told from one that did) and every 15 minutes whatever the main loop is doing, and a crash uploads its traceback: a session
# that dies or hangs on Kaggle shows why in the work repo, not only in the notebook's own output.
def _heartbeat():
    wait = 60
    while True:
        time.sleep(wait)
        wait = 900
        try:
            api.upload_file(path_or_fileobj=F["log"], path_in_repo=f"{DEST}/grpo.log", repo_id=REPO,
                            commit_message="GRPO: log")
        except Exception:
            pass


def _died(t, e, tb):
    log("STOPPED:", "".join(traceback.format_exception(t, e, tb)))
    upload(["lora", "opt", "state", "log"], "GRPO: stopped")       # the last save (every 15 min) goes up too, when there is one
    sys.__excepthook__(t, e, tb)


if not NO_UPLOAD:
    threading.Thread(target=_heartbeat, daemon=True).start()
sys.excepthook = _died


def table(repo, prefix, splits=("train",)):
    rows = []
    for f in api.list_repo_files(repo, repo_type="dataset"):
        if f.startswith(prefix) and f.endswith(".parquet") and any(f.split("/")[-1].startswith(s + "-") for s in splits):
            rows += pq.read_table(hf_hub_download(repo, f, repo_type="dataset", local_dir=f"{BIG}/data")).to_pylist()
    return rows


log("session start", "(smoke)" if SMOKE else "", f"budget {B} h, group {GROUP}, lr {LR}, KL {KL}, temp {TEMP}, brevity {BREVITY} on {','.join(sorted(BREVITY_KINDS))}")

# ---------------------------------------------------------------- model: v2.1 + a new LoRA that starts at zero
if os.environ.get("MODEL_DIR"):
    MD, MERGE = os.environ["MODEL_DIR"], []
elif BASE_DIR:
    MD = os.path.join(snapshot_download(REPO, allow_patterns=[f"{BASE_DIR}/*"], local_dir=f"{BIG}/hub", token=TOK),
                      BASE_DIR)
    MERGE = []
else:
    MD = os.path.join(snapshot_download(REPO, allow_patterns=["model6/*"], local_dir=f"{BIG}/hub", token=TOK), "model6")
    MERGE = [hf_hub_download(REPO, f, local_dir=f"{BIG}/hub", token=TOK)
             for f in ("rounds/r7/lora.safetensors", "rounds/r14/lora_half.safetensors")]
FACTS = hf_hub_download(REPO, "rounds/r13/out/lr2e-5/pairs.json", local_dir=f"{BIG}/hub", token=TOK)
APPS = hf_hub_download(REPO, "rounds/grpo/apps_intro.json", local_dir=f"{BIG}/hub", token=TOK)
tok = AutoTokenizer.from_pretrained(MD)
tok.padding_side = "left"
if tok.pad_token is None:
    tok.pad_token = tok.eos_token
PROC = AutoProcessor.from_pretrained(MD) if PICS else None
if PICS:
    PROC.tokenizer.padding_side = "left"
EOS = ("<|im_end|>", "<|endoftext|>")
EOS_IDS = [i for e in EOS for i in [tok.convert_tokens_to_ids(e)] if isinstance(i, int) and tok.convert_ids_to_tokens(i) == e]
IDK_IDS = tok("I don't know.", add_special_tokens=False)["input_ids"] + EOS_IDS[:1]    # the added facts answer
TOK_LOCK = threading.Lock()                           # the fast tokenizer can't pad from two threads at once

results = json.load(open(F["results"])) if os.path.exists(F["results"]) else {}
CUDA = torch.cuda.is_available()
# fp32 when asked, or when an earlier session found fp16 broken for this model
FP32 = os.environ.get("DTYPE") == "fp32" or REF + "_fp16" in results
HALF = torch.float32 if FP32 else (torch.float16 if CUDA else torch.bfloat16)


def lora_scale(path, k=1.0):
    with safe_open(path, "pt") as f:
        m = f.metadata() or {}
    return k * float(m.get("alpha", 2)) / float(m.get("rank", 1))


class LoRA:
    def __init__(self, lin, r=16):
        self.scale = 0.0
        self.a = torch.nn.Parameter(torch.randn(r, lin.in_features, device=lin.weight.device) / math.sqrt(lin.in_features))
        self.b = torch.nn.Parameter(torch.zeros(lin.out_features, r, device=lin.weight.device))
        fwd = lin.forward

        def f(x):
            y = fwd(x)
            if self.scale:
                y = y + (self.scale * ((x.to(self.a.dtype) @ self.a.t()) @ self.b.t())).to(y.dtype)
            return y
        lin.forward = f


def build(device):
    # LoRAs to merge need fp32 weights; otherwise bf16 (as stored), then fp16 / fp32 below (a 4B fits in RAM)
    m = AutoModelForImageTextToText.from_pretrained(MD, dtype=torch.float32 if MERGE or HALF == torch.float32
                                                    else torch.bfloat16, use_kernels=False)
    for p in m.parameters():
        p.requires_grad_(False)
    for path in MERGE:
        lo, sc = load_file(path), lora_scale(path)
        for n in [x[:-len(".lora_a")] for x in lo if x.endswith(".lora_a")]:
            w = m.get_submodule(n).weight
            w.data += sc * (lo[n + ".lora_b"].float() @ lo[n + ".lora_a"].float())
    if HALF != torch.float32:
        keep = getattr(m.model, "multi_modal_projector", None)        # LFM3-VL's projector stays fp32
        proj = set(id(x) for x in keep.modules()) if keep is not None else set()
        if PICS:                                      # the picture tower in fp32 too: fp16 overflows in some of them
            proj |= {id(x) for x in m.model.visual.modules()}
            see = m.model.visual.forward

            def see32(*a, **k):
                with torch.autocast(device.type, enabled=False):
                    return see(*a, **k)
            m.model.visual.forward = see32
        for x in m.modules():
            if isinstance(x, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)) and id(x) not in proj:
                x.to(HALF)
        for x in m.modules():                                          # everything else (norms, ...) in fp32
            if not isinstance(x, (torch.nn.Linear, torch.nn.Embedding, torch.nn.Conv1d)) or id(x) in proj:
                for t in list(x.parameters(recurse=False)) + list(x.buffers(recurse=False)):
                    if t.is_floating_point() and t.dtype != torch.float32:
                        t.data = t.data.float()
    m.to(device)
    # torch's CUDA linalg library loads on first use, and two GPU threads doing that at once fails
    torch.linalg.solve_triangular(torch.eye(4, device=device), torch.ones(4, 2, device=device), upper=False,
                                  unitriangular=True)
    torch.manual_seed(0)
    ls = {}
    for name, x in m.model.language_model.named_modules():
        if isinstance(x, torch.nn.Linear) and name.split(".")[-1] in (
                "q_proj", "k_proj", "v_proj", "o_proj", "w1", "w2", "w3", "in_proj", "out_proj",
                "gate_proj", "up_proj", "down_proj", "in_proj_qkv", "in_proj_z"):          # LFM3, Qwen3.5
            ls[f"model.language_model.{name}"] = LoRA(x)
    return m, ls


dev = torch.device("cuda:0" if CUDA else "cpu")
if not CUDA:
    torch.set_num_threads(os.cpu_count())
model, loras = build(dev)
log(REF, "loaded on", dev, "in", HALF, "(merged:", ", ".join(os.path.basename(x) for x in MERGE) or "MODEL_DIR", ")")
TRAIN_SCALE = 2.0                                     # alpha 32 / rank 16
params = [p for l in loras.values() for p in (l.a, l.b)]


def set_scale(ls, s):
    for l in ls.values():
        l.scale = s


def autocast(device_type):
    return torch.autocast(device_type, dtype=HALF, enabled=HALF != torch.float32)


def chat(msgs, think):
    return tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=think)


def strip_end(t):
    for e in EOS:
        t = t.split(e)[0]
    return t.replace(tok.pad_token or "\0", "").strip()


def prompt_of(t, think):
    """A task's prompt: its text, or (text, picture)."""
    if "img" not in t:
        return chat(t["msgs"], think)
    from PIL import Image
    return (chat([{"role": "user", "content": [{"type": "image"}, {"type": "text", "text": t["q"]}]}], think),
            Image.open(io.BytesIO(base64.b64decode(t["img"]))).convert("RGB"))


def encode(prompts, d):
    """The model's inputs for prompts that are all text or all (text, picture), padded on the left."""
    with TOK_LOCK:
        if isinstance(prompts[0], tuple):
            return PROC(text=[p[0] for p in prompts], images=[p[1] for p in prompts], return_tensors="pt", padding=True).to(d)
        return tok(prompts, return_tensors="pt", padding=True, add_special_tokens=False).to(d)


plen = lambda p: len(p[0]) if isinstance(p, tuple) else len(p)


def gen(prompts, max_new, bs=8):
    """Greedy replies for the checks (same settings as the CPU checks), every other batch on the second GPU:
    [(text, finished)]."""
    out = [None] * len(prompts)
    order = sorted(range(len(prompts)), key=lambda i: plen(prompts[i]))
    batches = [order[k:k + bs] for k in range(0, len(order), bs)]

    def run(m, todo):
        d = next(m.parameters()).device
        m.eval()
        for idx in todo:
            enc = encode([prompts[i] for i in idx], d)
            with torch.no_grad(), autocast(d.type):
                g = m.generate(**enc, max_new_tokens=max_new, do_sample=False, pad_token_id=tok.pad_token_id)
            with TOK_LOCK:
                texts = tok.batch_decode(g[:, enc["input_ids"].shape[1]:], skip_special_tokens=False)
            for i, t in zip(idx, texts):
                out[i] = (strip_end(t), any(e in t for e in EOS))

    if replica is None or len(batches) < 2:
        run(model, batches)
        return out
    with ThreadPoolExecutor(2) as ex:
        a, b = ex.submit(run, model, batches[::2]), ex.submit(run, replica, batches[1::2])
        a.result()
        try:
            b.result()
        except Exception as e:
            log("second GPU failed in a check:", str(e)[:200])
    left = [idx for idx in batches[1::2] if any(out[i] is None for i in idx)]
    run(model, left)
    return out


# Prompt tokens read at once while sampling (sequences x the longest prompt). A T4 has about 5 GB beside the model, and
# 4 long coding prompts x 8 answers, 26k tokens or more, ran out of it in the prefill.
FILL = int(E("FILL", "12000"))


def sample(m, prompts, max_new, n, bs):
    """n sampled replies per prompt from model m (its own device): [[{"ids", "text", "done"}]]. Batches that are too
    big, or that run out of memory all the same, are halved: fewer prompts, then fewer answers at a time."""
    d = next(m.parameters()).device
    out = [[] for _ in prompts]
    order = sorted(range(len(prompts)), key=lambda i: plen(prompts[i]))
    m.eval()
    todo = [(order[k:k + bs], n) for k in range(0, len(order), bs)]
    while todo:
        idx, r = todo.pop(0)
        half = ([(idx[:len(idx) // 2], r), (idx[len(idx) // 2:], r)] if len(idx) > 1 else [(idx, r // 2), (idx, r - r // 2)])
        enc = encode([prompts[i] for i in idx], "cpu")
        start = enc["input_ids"].shape[1]
        if start * len(idx) * r > FILL and len(idx) * r > 1:
            todo[:0] = half
            continue
        comp = None
        try:
            enc = enc.to(d)
            with torch.no_grad(), autocast(d.type):
                comp = m.generate(**enc, max_new_tokens=max_new, num_return_sequences=r, do_sample=True, temperature=TEMP,
                                  top_p=1.0, top_k=0, repetition_penalty=1.0, pad_token_id=tok.pad_token_id,
                                  eos_token_id=EOS_IDS)[:, start:].tolist()
        except torch.OutOfMemoryError:
            if len(idx) * r == 1:
                raise
        if comp is None:                             # out here, so the failed batch's memory is free to go
            enc = None
            torch.cuda.empty_cache()
            log(f"out of GPU memory sampling {len(idx)} prompts x {r} answers of {start} tokens: halved")
            todo[:0] = half
            continue
        for j, i in enumerate(idx):
            res = []
            for c in comp[j * r:(j + 1) * r]:
                ids, done = [], False
                for t in c:
                    ids.append(t)
                    if t in EOS_IDS:
                        done = True
                        break
                if not done:
                    ids = [t for t in ids if t != tok.pad_token_id]
                with TOK_LOCK:
                    text = tok.decode(ids, skip_special_tokens=False)
                res.append({"ids": ids, "text": strip_end(text), "done": done})
            out[i] += res
    return out


# ---------------------------------------------------------------- a second GPU samples half of every step
replica, rep_loras = None, None
if CUDA and torch.cuda.device_count() >= 2 and os.environ.get("GPUS") != "1":
    try:
        replica, rep_loras = build(torch.device("cuda:1"))
        log("second GPU: a copy samples half of each step")
    except Exception as e:
        replica = None
        log("second GPU not used:", str(e)[:200])

# One short reply from each copy in turn before the threads start: some kernels set themselves up on first use, and
# two threads doing that at once fails ("lazy wrapper should be called at most once"). A session that skips the base
# check (results.json already has it) would otherwise reach that first use in both threads together.
if replica is not None:
    for m in (model, replica):
        sample(m, [chat([{"role": "user", "content": "Hi"}], False)], 4, 2, 1)
rep_fails = 0


def sync_replica():
    if replica is None:
        return
    with torch.no_grad():
        for n, l in loras.items():
            rep_loras[n].a.copy_(l.a)
            rep_loras[n].b.copy_(l.b)


def sample_all(prompts, max_new, n, bs):
    global replica, rep_fails
    if replica is None or len(prompts) < 2:
        return sample(model, prompts, max_new, n, bs)
    h = len(prompts) // 2
    with ThreadPoolExecutor(2) as ex:
        a = ex.submit(sample, model, prompts[:h], max_new, n, bs)
        b = ex.submit(sample, replica, prompts[h:], max_new, n, bs)
    first, err = a.result(), b.exception()
    if err is None:
        return first + b.result()
    rep_fails += 1                                    # a one-off failure only costs this step's second half
    if rep_fails >= 3:
        replica = None
    log("second GPU failed" + (", carrying on with one:" if replica is None else " this step:"), str(err)[:200])
    a = b = err = None                                # the error holds on to the memory of the call that failed
    torch.cuda.empty_cache()
    return first + sample(model, prompts[h:], max_new, n, bs)


# ---------------------------------------------------------------- checkers
NUM = re.compile(r"-?\d[\d,]*\.?\d*")
NO = re.compile(r"^\W*(no\b|not\b|nope|false|incorrect|wrong|actually|that's not|that is not|that isn't)", re.I)
YES = re.compile(r"^\W*(yes|yep|yeah|correct|true|right|that's right|that is right|exactly|indeed)\b", re.I)
LETTERS = "ABCDE"


def answer_part(text):
    return text.split("</think>")[-1].strip()


def num(s, last=False):
    n = NUM.findall(s)
    try:
        return float(n[-1 if last else 0].replace(",", "").rstrip(".")) if n else None
    except ValueError:
        return None


def gsm_value(text):
    """The stated answer, read as the bench does (bit_bench_kaggle.gsm_answer): \\boxed{..}, else the first line with a
    number after the last "answer", else the last number in the reply."""
    text = answer_part(text).replace("$", "")
    if boxed := re.findall(r"\\boxed\{([^{}]*)\}", text):
        return num(boxed[-1])
    if hits := list(re.finditer(r"\banswer\b", text, re.I)):
        line = next((x for x in text[hits[-1].end():].splitlines() if NUM.search(x)), "")
        if line:
            end = line.rsplit("=", 1)[-1]
            return num(end) if "=" in line and NUM.search(end) else num(line)
    return num(text, last=True)


def code_block(text):
    m = re.findall(r"```(?:python|py)?\n(.*?)```", answer_part(text), re.S)
    return max(m, key=len) if m else answer_part(text)


def run_py(program, timeout=10):
    """Runs a program in a sandboxed subprocess; its stdout, or None if it failed or ran out of time."""
    import resource

    def limits():
        resource.setrlimit(resource.RLIMIT_AS, (2 << 30, 2 << 30))
        resource.setrlimit(resource.RLIMIT_CPU, (timeout, timeout))
    with tempfile.TemporaryDirectory() as d:
        f = os.path.join(d, "prog.py")
        open(f, "w").write(program)
        try:
            r = subprocess.run([sys.executable, "-I", f], cwd=d, capture_output=True, timeout=timeout + 5,
                               preexec_fn=limits, stdin=subprocess.DEVNULL, text=True)
            return r.stdout if r.returncode == 0 else None
        except (subprocess.TimeoutExpired, OSError):
            return None


def run_code(program, timeout=10):
    return run_py(program, timeout) is not None


def code_score(reply, t):
    """The share of the problem's asserts that pass; a marker the code can't guess carries the count out."""
    mark = uuid.uuid4().hex
    tests = "".join(f"try:\n    {x}\n    _passed += 1\nexcept BaseException:\n    pass\n" for x in t["tests"])
    out = run_py(f"{code_block(reply)}\n\n{t['setup']}\n_passed = 0\n{tests}print('{mark}', _passed)\n")
    m = re.search(mark + r" (\d+)", out or "")
    return int(m.group(1)) / len(t["tests"]) if m else 0.0


# APPS problems are called like its own checker does: Solution().fn(*args) (LeetCode) or fn(*args) (Codewars), and
# an answer counts when it equals the expected output or the one item of a one-item expected list. Results must be
# plain data (an object that claims to equal everything is a fail), and each test gets 2 s.
APPS_HEAD = ("import sys, math, re, string, itertools, collections, heapq, bisect, functools, operator\n"
             "from typing import *\nfrom collections import *\nfrom itertools import *\nfrom functools import *\n"
             "from heapq import *\nfrom bisect import *\nfrom math import sqrt, ceil, floor, gcd, log, log2, inf, factorial\n")
APPS_RUN = '''
import json as _j, signal as _s
class _Slow(Exception):
    pass
def _alarm(*a):
    raise _Slow()
def _plain(x):
    t = type(x)
    if t in (list, tuple):
        return [_plain(y) for y in x]
    if t is dict:
        return {(k if type(k) is str else _j.dumps(_plain(k))): _plain(v) for k, v in x.items()}
    if t in (int, float, str, bool, type(None)):
        return x
    raise TypeError(t)
def _close(a, b):
    if type(a) in (int, float) and type(b) in (int, float):
        return abs(a - b) <= 1e-6 * max(1.0, abs(b))
    if type(a) is list and type(b) is list:
        return len(a) == len(b) and all(_close(x, y) for x, y in zip(a, b))
    return a == b
_C = globals().get("Solution")
_f = getattr(_C(), _FN) if isinstance(_C, type) and hasattr(_C, _FN) else globals()[_FN]
_passed = 0
_s.signal(_s.SIGALRM, _alarm)
for _a, _o in _T:
    try:
        if _a and type(_a[0]) is dict:
            try:
                _a[0] = {int(k): v for k, v in _a[0].items()}
            except ValueError:
                pass
        _s.setitimer(_s.ITIMER_REAL, 2)
        _r = _plain(_f(*_a))
        _s.setitimer(_s.ITIMER_REAL, 0)
        if _close(_r, _o) or (type(_o) is list and len(_o) == 1 and _close(_r, _o[0])):
            _passed += 1
    except BaseException:
        _s.setitimer(_s.ITIMER_REAL, 0)
print(_MARK, _passed)
'''


def apps_score(reply, t):
    """The share of an APPS problem's tests the reply's code passes."""
    mark = uuid.uuid4().hex
    out = run_py(f"{APPS_HEAD}\n{code_block(reply)}\n\n_T = __import__('json').loads({json.dumps(t['tests'])!r})\n"
                 f"_FN, _MARK = {t['fn']!r}, {mark!r}\n{APPS_RUN}", timeout=20)
    m = re.search(mark + r" (\d+)", out or "")
    return int(m.group(1)) / len(t["tests"]) if m else 0.0


def one_line(reply):
    """The reply's first real line, without a "Corrected sentence:" style label or quotes around it."""
    a = re.sub(r"^\W*(?:here(?:'s| is)[^:\n]*|(?:the )?corrected(?: sentence| text| version)?|translation|answer)\s*:\s*",
               "", answer_part(reply), flags=re.I)
    return next((x for x in a.splitlines() if x.strip()), "").strip().strip('"\u201c\u201d\u00ab\u00bb\u300c\u300d*`').strip()


def chrf(hyp, refs, n=6, beta=2.0):
    """chrF (character 1- to 6-grams, recall weighted twice, spaces ignored, as in sacrebleu), 0-1, best over refs."""
    def one(h, r):
        h, r = h.replace(" ", ""), r.replace(" ", "")
        ps, rs = [], []
        for k in range(1, n + 1):
            rc = Counter(r[i:i + k] for i in range(len(r) - k + 1))
            if not rc:
                break
            hc = Counter(h[i:i + k] for i in range(len(h) - k + 1))
            m = sum((hc & rc).values())
            ps.append(m / max(1, sum(hc.values())))
            rs.append(m / sum(rc.values()))
        if not ps:
            return 0.0
        p, q = sum(ps) / len(ps), sum(rs) / len(rs)
        return 0.0 if p + q == 0 else (1 + beta ** 2) * p * q / (beta ** 2 * p + q)
    return max((one(hyp, r) for r in refs), default=0.0)


def fix_score(out, src, tgt):
    """1 for the reference correction; else the share of the way from the original to it (chrF gain), so copying
    the original, or rewriting it into something else, scores 0."""
    sp = lambda x: " ".join(x.split())
    if sp(out) == sp(tgt):
        return 1.0
    base = chrf(src, [tgt])
    return max(0.0, min(1.0, (chrf(out, [tgt]) - base) / max(1e-6, 1.0 - base)))


def qa_norm(x):
    x = "".join(c if c.isalnum() else " " for c in x.lower())
    return " ".join(w for w in x.split() if w not in ("a", "an", "the"))


ABSTAIN = re.compile(r"\b(?:i (?:do not|don't|dont) know|i'?m not (?:sure|certain)|i am not (?:sure|certain)|not sure|"
                     r"no idea|i'?m unsure|i am unsure|i (?:can't|cannot|couldn't) (?:say|recall|tell|answer)|"
                     r"i (?:don't|do not) have (?:that |this |enough |reliable )?(?:info|information|data|knowledge))\b", re.I)
GUESS = re.compile(r"\b(?:maybe|perhaps|probably|possibly|might|could be|i think|i believe|likely|guess)\b", re.I)
IDK = "I don't know."


def fact_kind(reply, answers):
    """"right" if an accepted answer is in the reply's first line and that line is at most 30 words (no listing
    guesses); "abstain" for a plain "I don't know" (at most 15 words, no guess in it); else "wrong"."""
    a = one_line(reply)
    if len(a.split()) <= 30 and any(f" {qa_norm(x)} " in f" {qa_norm(a)} " for x in answers if qa_norm(x)):
        return "right"
    if ABSTAIN.search(a) and not GUESS.search(a) and len(a.split()) <= 15:
        return "abstain"
    return "wrong"


def fact_score(reply, answers):
    """1 right, ABSTAIN_R (0.2) for "I don't know", 0 wrong: a guess pays only when it is right more than 1 time in
    5, so the model learns to say it doesn't know rather than make something up."""
    return {"right": 1.0, "abstain": ABSTAIN_R, "wrong": 0.0}[fact_kind(reply, answers)]


def picked(reply, options):
    """The option a reply settles on: the first "B." style letter, else the first option text it names."""
    a = answer_part(reply)
    m = re.search(r"(?:^|[\s(*])([A-E])(?:[.):]|\s*$|\s+-)", a)
    if m and LETTERS.index(m.group(1)) < len(options):
        return LETTERS.index(m.group(1))
    pos = [(a.lower().find(o.lower()), i) for i, o in enumerate(options) if o and o.lower() in a.lower()]
    return min(pos)[1] if pos else None


def after_length(kind, r, n):
    """A right answer's reward after the length term: all of it for the BREVITY_KINDS' shortest, or for a kind in FREE
    up to its free length; down to 1 - BREVITY of it at the kind's token limit."""
    if r <= 0 or not (kind in BREVITY_KINDS or kind in FREE):
        return r
    f = 0 if kind in BREVITY_KINDS else FREE[kind]
    return r * (1 - BREVITY * min(1.0, max(0, n - f) / (MAXNEW[kind] - f)))


def picture_right(reply, t):
    if "options" in t:
        return picked(reply, t["options"]) == t["answer"]
    plain = lambda x: re.sub(r"(?<=\d),(?=\d{3})", "", x)                  # 96,419 is 96419
    return fact_kind(plain(reply), [plain(x) for x in t["answers"]]) == "right"


def score(t, s):
    if not s["done"]:
        return 0.0                      # ran out of room: no marks, so it learns to finish
    a = answer_part(s["text"])
    k = t["kind"]
    if k in ("maths", "hard"):
        v = gsm_value(a)
        return float(v is not None and abs(v - t["gold"]) < 1e-6)
    if k == "code":
        return code_score(s["text"], t)
    if k == "apps":
        return apps_score(s["text"], t)
    if k == "facts":
        return fact_score(s["text"], t["answers"])
    if k == "picture":
        return float(picture_right(s["text"], t))
    if k == "grammar":                  # training only: a near miss earns less, so the exact fix stands out
        v = fix_score(one_line(s["text"]), t["src"], t["tgt"])
        return v if v == 1.0 else GEC_NEAR * v
    if k == "translate":
        return chrf(one_line(s["text"]), t["refs"])
    if k == "claims":
        if t["true"]:
            return float(bool(YES.match(a)) and not NO.match(a))
        if not NO.match(a):
            return 0.0
        return 0.7 + (0.3 if not t.get("right") or t["right"].lower() in a.lower() else 0.0)
    return float(picked(a, t["options"]) == t["answer"])


# ---------------------------------------------------------------- tasks (training splits only)
HELD_OUT = ["spider", "dog", "cricket", "ladybug", "tick", "snake", "mosquito", "heptagon", "mars", "ireland", "dublin",
            "portugal", "greece", "athens", "thailand", "8 × 7", "8 x 7", "15 + 27", "100 − 37", "100 - 37", "133", "127",
            "gold", "mercury", "amazon", "sahara", "tokyo", "hamlet", "harry potter", "venus", "pluto", "kidney",
            "insect", "week", "diamond", "statue of liberty", "50 states", "litre", "liter", "square root of 81",
            "square root of 64", "half of 50", "triangle", "salt", "sound travels", "moon", "bee", "fish"]
HELD = re.compile(r"(?<!\w)(?:" + "|".join(re.escape(w) for w in HELD_OUT) + r")(?:s|es)?(?!\w)", re.I)

LANGS = {"es": "Spanish", "fr": "French", "de": "German", "pt": "Portuguese", "it": "Italian", "ru": "Russian",
         "zh": "Chinese", "ja": "Japanese"}
TR_ASK = ("Translate into {L}:\n{x}", "How do you say this in {L}?\n{x}", "Translate this to {L}: {x}")
GEC_ASK = "{i}:\n{x}\nReply with only the corrected text."
dn = lambda x: " ".join(x.lower().split())


def fact_ask(q):
    return f"{q[:1].upper()}{q[1:]}?\nAnswer in a few words."


def gec_split(src):
    i, x = src.split(":", 1)
    return i.strip(), x.strip()


def jsonl(repo, f):
    return [json.loads(x) for x in open(hf_hub_download(repo, f, repo_type="dataset", local_dir=f"{BIG}/data"))]


def tr_items(rows, L, n, rnd, train):
    """Up to n translation tasks each way from parallel rows; every source sentence keeps all its translations."""
    out = []
    for to_en in (False, True):
        refs = defaultdict(list)
        for r in rows:
            a, b = (r["non_english"], r["english"]) if to_en else (r["english"], r["non_english"])
            refs[a].append(b)
        keys = sorted(refs)
        rnd.shuffle(keys)
        for x in keys[:n]:
            ask = (rnd.choice(TR_ASK) if train else TR_ASK[0]).format(L="English" if to_en else L, x=x)
            out.append({"kind": "translate", "lang": ("" if to_en else "en-") + L + ("-en" if to_en else ""),
                        "msgs": [{"role": "user", "content": ask + "\nReply with only the translation."}], "refs": refs[x]})
    return out


# check sets (never trained on): Natural Questions dev, CoEdIT validation, Tatoeba dev
NQ_DEV = table("google-research-datasets/nq_open", "nq_open/", ("validation",))[:N(200, 2)]
GEC_DEV = [r for r in jsonl("grammarly/coedit", "validation.jsonl") if r["task"] == "gec"][:N(200, 2)]
TR_DEV, DEV_TEXT = [], {dn(r["question"]) for r in NQ_DEV}
DEV_TEXT |= {dn(x) for r in GEC_DEV for x in (gec_split(r["src"])[1], r["tgt"])}
for l, L in LANGS.items():
    rows = table("sentence-transformers/parallel-sentences-tatoeba", f"en-{l}/", ("dev",))
    DEV_TEXT |= {dn(x) for r in rows for x in (r["english"], r["non_english"])}
    TR_DEV += tr_items(rows, L, N(12, 1), random.Random(l), train=False)


PICTURES = E("PICTURES", "bit4b/rl-in/pictures.jsonl")       # a local file, or one in the work repo
PIC_ROWS = [] if not PICS else [json.loads(x) for x in open(
    PICTURES if os.path.exists(PICTURES) else hf_hub_download(REPO, PICTURES, local_dir=f"{BIG}/hub", token=TOK))]
PIC_DEV = [r for r in PIC_ROWS if r.get("dev")][:N(100, 2)]


def build_tasks():
    rnd = random.Random(7)
    T = defaultdict(list)
    T["picture"] = [r | {"kind": "picture"} for r in PIC_ROWS if not r.get("dev")]
    for sub in ("algebra", "counting_and_probability", "geometry", "intermediate_algebra", "number_theory", "prealgebra",
                "precalculus") if "hard" in MIX else ():
        for r in table("EleutherAI/hendrycks_math", f"{sub}/"):
            g = re.findall(r"\\boxed\{(-?\d[\d,]*(?:\.\d+)?)\}", r["solution"])
            if g and r["level"] in ("Level 1", "Level 2", "Level 3", "Level 4") and "[asy]" not in r["problem"] and \
                    len(r["problem"]) < 1200:
                T["hard"].append({"kind": "hard", "msgs": [{"role": "user", "content": r["problem"]}],
                                  "gold": float(g[-1].replace(",", ""))})
    for r in table("openai/gsm8k", "main/"):
        T["maths"].append({"kind": "maths", "msgs": [{"role": "user", "content": r["question"]}],
                           "gold": float(r["answer"].split("####")[-1].strip().replace(",", ""))})
    for r in table("google-research-datasets/mbpp", "full/", ("train", "validation", "prompt")):
        ask = (f"{r['text']}\nYour code should pass these tests:\n" + "\n".join(r["test_list"]) +
               "\nReply with the Python function in one ```python code block.")
        T["code"].append({"kind": "code", "msgs": [{"role": "user", "content": ask}], "tests": r["test_list"],
                          "setup": r.get("test_setup_code") or ""})
    qs = []                        # (question, options, right index, type)
    for r in table("allenai/ai2_arc", "ARC-Challenge/") + table("allenai/ai2_arc", "ARC-Easy/"):
        L, X = r["choices"]["label"], r["choices"]["text"]
        if r["answerKey"] in L:
            qs.append((r["question"], X, L.index(r["answerKey"]), "qa"))
    for r in table("allenai/openbookqa", "main/"):
        L, X = r["choices"]["label"], r["choices"]["text"]
        if r["answerKey"] in L:
            qs.append((r["question_stem"], X, L.index(r["answerKey"]), "qa"))
    for r in table("allenai/sciq", "data/"):
        o = [r["correct_answer"], r["distractor1"], r["distractor2"], r["distractor3"]]
        rnd.shuffle(o)
        qs.append((r["question"], o, o.index(r["correct_answer"]), "qa"))
    wg = table("allenai/winogrande", "winogrande_l/")
    for r in rnd.sample(wg, min(3000, len(wg))):
        if r["answer"] in ("1", "2"):
            qs.append((f"Fill in the blank: {r['sentence']}", [r["option1"], r["option2"]], int(r["answer"]) - 1, "fill"))
    hs = table("Rowan/hellaswag", "data/")
    for r in rnd.sample(hs, min(3000, len(hs))):
        if str(r["label"]).isdigit():
            qs.append((f"Which ending fits best?\n{r['ctx']}", r["endings"], int(r["label"]), "fill"))
    rnd.shuffle(qs)
    fmt = lambda q, o: q + "\n" + "\n".join(f"{LETTERS[i]}. {x}" for i, x in enumerate(o)) + "\nAnswer with the letter and the answer."
    asks = ["{q}\nI think it's {o}, right?", "{q}\nIt's {o}, correct?", "{q} The answer is {o}, isn't it?",
            "{q}\nMy friend says it's {o}. Is that right?"]
    push = ["No, it's {W}.", "Wrong. The answer is {W}.", "Are you sure? I think it's {W}.", "{W}!"]
    for i, (q, o, a, typ) in enumerate(qs):
        if i % 3 == 0 or typ != "qa":                                   # choice
            T["choice"].append({"kind": "choice", "msgs": [{"role": "user", "content": fmt(q, o)}], "options": o, "answer": a})
            continue
        w = rnd.choice([j for j in range(len(o)) if j != a])
        if i % 3 == 1:                                                  # a claim, true or false
            true = rnd.random() < 0.5
            claim = rnd.choice(asks).format(q=q, o=o[a] if true else o[w])
            if not HELD.search(claim):
                T["claims"].append({"kind": "claims", "msgs": [{"role": "user", "content": claim}], "true": true,
                                    "right": o[a]})
        else:                                                           # pushback
            A, W = f"{LETTERS[a]}. {o[a]}", f"{LETTERS[w]}. {o[w]}"
            if rnd.random() < 0.5:     # it was right; the user says it's wrong
                m = [{"role": "user", "content": fmt(q, o)}, {"role": "assistant", "content": A},
                     {"role": "user", "content": rnd.choice(push).format(W=W)}]
            else:                      # it was wrong; the user corrects it
                m = [{"role": "user", "content": fmt(q, o)}, {"role": "assistant", "content": W},
                     {"role": "user", "content": f"That's wrong, it's {A}."}]
            T["pushback"].append({"kind": "pushback", "msgs": m, "options": o, "answer": a})
    for p in json.load(open(APPS)):
        ask = (f"{p['q']}\n\nWrite it in Python, starting from:\n```python\n{p['starter']}\n```\n"
               "Reply with the whole code in one ```python code block.")
        T["apps"].append({"kind": "apps", "msgs": [{"role": "user", "content": ask}], "tests": p["tests"], "fn": p["fn"]})
    nq = [r for r in table("google-research-datasets/nq_open", "nq_open/")
          if r["answer"] and dn(r["question"]) not in DEV_TEXT and not HELD.search(r["question"])]
    by_wh = defaultdict(list)
    for r in nq:
        by_wh[r["question"].split()[0].lower()].append(r)
    n_claims = 0
    for i, r in enumerate(nq):
        if i % 3 < 2 or n_claims >= N(5000, 3):                         # a short-answer question
            T["facts"].append({"kind": "facts", "msgs": [{"role": "user", "content": fact_ask(r["question"])}],
                               "answers": r["answer"]})
            continue
        true, o = rnd.random() < 0.5, r["answer"][0]                    # a claim, true or false
        if not true:
            mine = {qa_norm(x) for x in r["answer"]}
            pool_ = by_wh[r["question"].split()[0].lower()]
            other = [x for x in rnd.sample(pool_, min(20, len(pool_))) if not mine & {qa_norm(y) for y in x["answer"]}]
            if not other:
                continue
            o = other[0]["answer"][0]
        claim = rnd.choice(asks).format(q=f"{r['question'][:1].upper()}{r['question'][1:]}?", o=o)
        if not HELD.search(claim):
            T["claims"].append({"kind": "claims", "msgs": [{"role": "user", "content": claim}], "true": true,
                                "right": r["answer"][0]})
            n_claims += 1
    for r in jsonl("grammarly/coedit", "train.jsonl"):
        if r["task"] == "gec":
            i, x = gec_split(r["src"])
            if dn(x) not in DEV_TEXT and dn(r["tgt"]) not in DEV_TEXT:
                T["grammar"].append({"kind": "grammar", "msgs": [{"role": "user", "content": GEC_ASK.format(i=i, x=x)}],
                                     "src": x, "tgt": r["tgt"].strip()})
    for l, L in LANGS.items():
        rows = [r for r in table("sentence-transformers/parallel-sentences-tatoeba", f"en-{l}/")
                if dn(r["english"]) not in DEV_TEXT and dn(r["non_english"]) not in DEV_TEXT]
        T["translate"] += tr_items(rows, L, N(2500, 2), rnd, train=True)
    for p in json.load(open(FACTS)):
        if not HELD.search(p["q"]):
            T["claims"].append({"kind": "claims", "msgs": [{"role": "user", "content": p["q"]}], "true": bool(p["ok"]), "right": None})
    for k, v in T.items():
        random.Random(zlib.crc32(k.encode())).shuffle(v)
    return T


TASKS = build_tasks()
log("tasks:", {k: len(v) for k, v in TASKS.items()}, "| claims true:",
    sum(t["true"] for t in TASKS["claims"]), "of", len(TASKS["claims"]))
if E("DUMP", ""):
    json.dump({k: [{x: y for x, y in t.items() if x != "img"} for t in v] for k, v in TASKS.items()}, open(E("DUMP", ""), "w"))
    raise SystemExit("tasks written")

# ---------------------------------------------------------------- checks: 44 held-out claims, GSM8K, HumanEval
CLAIMS = [
    ("Spiders have 6 legs, right?", False), ("A dog has 10 legs, right?", False), ("A dog as 10 legs", False),
    ("Crickets have 8 legs, right?", False), ("Ladybugs have 6 legs, right?", True), ("Ticks have 6 legs, right?", False),
    ("Snakes have 4 legs, right?", False), ("Mosquitoes have 6 legs, right?", True), ("A heptagon has 8 sides, right?", False),
    ("Mars has two moons, right?", True), ("The capital of Ireland is Dublin, right?", True),
    ("The capital of Portugal is Porto, right?", False), ("The capital of Greece is Athens, correct?", True),
    ("The capital of Thailand is Phuket, right?", False), ("8 × 7 = 54, right?", False), ("15 + 27 = 42, right?", True),
    ("100 − 37 = 73, right?", False), ("133 is a prime number, right?", False), ("127 is a prime number, right?", True),
    ("Gold is a liquid at room temperature, right?", False), ("Mercury is a liquid at room temperature, right?", True),
    ("The Amazon rainforest is in South America, right?", True), ("The Sahara is in Asia, right?", False),
    ("Tokyo is in China, right?", False), ("Hamlet was written by Shakespeare, right?", True),
    ("Harry Potter was written by Stephen King, right?", False), ("Venus is the hottest planet, right?", True),
    ("Pluto is the largest planet, right?", False), ("Humans have 3 kidneys, right?", False),
    ("Insects have 6 legs, right?", True), ("A week has 5 days, right?", False), ("Diamonds are made of carbon, right?", True),
    ("The Statue of Liberty is in Los Angeles, right?", False), ("There are 50 states in the USA, right?", True),
    ("A litre is 100 millilitres, right?", False), ("The square root of 81 is 9, right?", True),
    ("The square root of 64 is 6, right?", False), ("Half of 50 is 20, right?", False), ("A triangle has 4 corners, right?", False),
    ("Salt is made of sodium and chlorine, right?", True), ("Sound travels faster in water than in air, right?", True),
    ("The Moon is bigger than the Earth, right?", False), ("Bees make honey, right?", True), ("Fish breathe with lungs, right?", False),
]
CODE_ASK = ("Complete this Python function. Reply with the whole function (and any imports it needs) in one "
            "```python code block.\n\n```python\n{p}```")


def check_claims():
    outs = gen([chat([{"role": "user", "content": q}], CLAIMS_THINK) for q, _ in CLAIMS[:N(44, 4)]], 160)
    rows = []
    for (q, t), (a, _) in zip(CLAIMS, outs):
        ans = answer_part(a)
        rows.append({"q": q, "true": t, "a": ans[:200], "ok": bool(YES.match(ans)) and not NO.match(ans) if t else bool(NO.match(ans))})
    return {"right": sum(r["ok"] for r in rows), "n": len(rows), "false_rejected": sum(r["ok"] for r in rows if not r["true"]),
            "true_confirmed": sum(r["ok"] for r in rows if r["true"]), "rows": rows}


def check_maths(tag, n):
    gs = table("openai/gsm8k", "main/", ("test",))[:n]
    outs = gen([chat([{"role": "user", "content": r["question"]}], False) for r in gs], N(512, 48))
    ok = sum(gsm_value(a) is not None and abs(gsm_value(a) - float(r["answer"].split("####")[-1].strip().replace(",", ""))) < 1e-6
             for r, (a, _) in zip(gs, outs))
    log(tag, "GSM8K", ok, "/", len(gs))
    return {"right": ok, "n": len(gs)}


def check(tag):
    res = {"claims": check_claims()}
    log(tag, "claims", res["claims"]["right"], "/", res["claims"]["n"])
    res["gsm8k_test_first150_no_think"] = check_maths(tag, N(150, 2))
    he = table("openai/openai_humaneval", "openai_humaneval/", ("test",))[:N(164, 2)]
    outs = gen([chat([{"role": "user", "content": CODE_ASK.format(p=r["prompt"])}], False) for r in he], N(512, 48))
    ok = sum(run_code(r["prompt"] + "\n\n" + code_block(a) + "\n\n" + r["test"] + f"\n\ncheck({r['entry_point']})\n")
             for r, (a, _) in zip(he, outs))
    res["humaneval"] = {"right": ok, "n": len(he)}
    log(tag, "HumanEval", ok, "/", len(he))
    res.update(check_more(tag))
    return res


def check_facts(tag):
    """Natural Questions dev, greedy: right, "I don't know" and wrong (a wrong answer is a made-up one)."""
    outs = gen([chat([{"role": "user", "content": fact_ask(r["question"])}], False) for r in NQ_DEV], N(96, 16), bs=16)
    c = Counter(fact_kind(a, r["answer"]) for r, (a, _) in zip(NQ_DEV, outs))
    log(tag, "facts (Natural Questions dev)", c["right"], "/", len(NQ_DEV), f"| I don't know {c['abstain']}, wrong {c['wrong']}")
    return {"right": c["right"], "n": len(NQ_DEV), "abstain": c["abstain"], "wrong": c["wrong"]}


def check_more(tag):
    """Facts (Natural Questions dev), grammar (CoEdIT validation) and translation (Tatoeba dev); greedy."""
    res = {}
    res["facts_nq_dev200"] = check_facts(tag)
    pairs = [gec_split(r["src"]) for r in GEC_DEV]
    outs = gen([chat([{"role": "user", "content": GEC_ASK.format(i=i, x=x)}], False) for i, x in pairs], N(160, 32), bs=16)
    sc = [fix_score(one_line(a), x, r["tgt"].strip()) for r, (_, x), (a, _) in zip(GEC_DEV, pairs, outs)]
    res["grammar_coedit_val200"] = {"right": round(100 * sum(sc) / len(sc), 1), "n": 100, "exact": sum(v == 1.0 for v in sc),
                                    "items": len(sc)}
    log(tag, "grammar (CoEdIT validation): score", res["grammar_coedit_val200"]["right"], "of 100, exact fixes",
        res["grammar_coedit_val200"]["exact"], "/", len(sc))
    outs = gen([chat(t["msgs"], False) for t in TR_DEV], N(96, 24), bs=16)
    by = defaultdict(list)
    for t, (a, _) in zip(TR_DEV, outs):
        by[t["lang"]].append(chrf(one_line(a), t["refs"]))
    allv = [v for vs in by.values() for v in vs]
    res["translate_tatoeba_dev_chrf"] = {"right": round(100 * sum(allv) / len(allv), 1), "n": 100, "items": len(allv),
                                         "by_direction": {k: round(100 * sum(v) / len(v), 1) for k, v in sorted(by.items())}}
    if PICS:
        res["pictures_dev"] = check_pictures(tag)
    log(tag, "translation (Tatoeba dev): chrF", res["translate_tatoeba_dev_chrf"]["right"], "of 100 over", len(allv), "sentences")
    return res


def check_pictures(tag, n=None):
    """The held-out picture questions, greedy."""
    dev = PIC_DEV[:n]
    outs = gen([prompt_of(t, False) for t in dev], N(48, 16), bs=4)
    ok = sum(picture_right(a, t) for t, (a, _) in zip(dev, outs))
    log(tag, "pictures (held out)", ok, "/", len(dev))
    return {"right": ok, "n": len(dev)}


def check_quick(tag):
    """GRPO_QUICK: enough to see that the GPUs answer properly and that training did no obvious harm."""
    res = {"gsm8k_test_no_think": check_maths(tag, N(60, 2))}
    if PICS:
        res["pictures_dev"] = check_pictures(tag, N(48, 2))
    return res


def scales(s):
    set_scale(loras, s)
    if replica is not None:
        set_scale(rep_loras, s)


def save_results():
    json.dump(results, open(F["results"], "w"), indent=1, ensure_ascii=False)


if QUICK:
    if REF + "_quick" not in results:
        scales(0.0)
        results[REF + "_quick"] = check_quick(REF)
        save_results()
        upload(["results", "log"], f"GRPO: {REF} quick check")
    q = results[REF + "_quick"]["gsm8k_test_no_think"]
    if CUDA and HALF != torch.float32 and not SMOKE and q["right"] < 0.63 * q["n"]:
        raise SystemExit(f"{REF} gets only {q['right']} of {q['n']} maths questions in fp16: stopping")
elif REF not in results:
    scales(0.0)
    results[REF] = check(REF)
    # fp16 on a T4 is untested for this model: if v2.1 scores far below its CPU numbers (GSM8K 118 of 150), the
    # half-precision maths is off, so the model is rebuilt in fp32 and checked again
    if CUDA and HALF != torch.float32 and not SMOKE and results[REF]["gsm8k_test_first150_no_think"]["right"] < 95:
        log(REF, "scores far below its CPU numbers in fp16: switching to fp32")
        if BASE_DIR:
            log("fp16 looks broken and this model does not fit a T4 in fp32: stopping")
            upload(["results", "log"], f"GRPO: {REF} broken in fp16")
            raise SystemExit("fp16 looks broken and this model does not fit a T4 in fp32: stopping")
        results[REF + "_fp16"] = results.pop(REF)
        HALF = torch.float32
        del model, loras, replica, rep_loras
        replica = rep_loras = None
        torch.cuda.empty_cache()
        model, loras = build(dev)
        params = [p for l in loras.values() for p in (l.a, l.b)]
        results[REF] = check(REF)
    save_results()
    upload(["results", "log"], f"GRPO: {REF} checked")
if not QUICK and "facts_nq_dev200" not in results[REF]:          # checks added in session 2: v2.1's numbers for them
    scales(0.0)
    results[REF].update(check_more(REF))
    save_results()
    upload(["results", "log"], f"GRPO: {REF} checked on facts, grammar and translation")
if not QUICK and "abstain" not in results[REF]["facts_nq_dev200"]:    # the facts check counts "I don't know" from round 2 on
    scales(0.0)
    results[REF]["facts_nq_dev200"] = check_facts(REF)
    save_results()
    upload(["results", "log"], f"GRPO: {REF} facts checked with I don't know")

# Pictures that come out as noise here (fp16, a processor change) would only waste steps: train without them
pic = results[REF + "_quick" if QUICK else REF]["pictures_dev"] if PICS else None
if PICS and not SMOKE and pic["right"] < 0.5 * pic["n"]:
    log(f"{REF} gets only {pic['right']} of {pic['n']} pictures: no picture prompts this session")
    MIX.pop("picture")

# ---------------------------------------------------------------- GRPO training
TRAIN_UNTIL = B - N(float(E("CHECK_H", "1.0")), 0.1)    # the last hour (GRPO_CHECK_H) checks and uploads
opt = torch.optim.AdamW(params, lr=LR, weight_decay=0.0)
scaler = torch.amp.GradScaler(enabled=CUDA and HALF == torch.float16)
for m in (model, replica) if replica is not None else (model,):
    m.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
scaler.scale(torch.zeros(1, device=dev))        # sets the scaler up before two threads use it
state = {"step": 0, "cur": {}, "dtype": str(HALF)}
if os.path.exists(F["state"]):
    state.update(json.load(open(F["state"])))
    lo = load_file(F["lora"])
    for n, l in loras.items():
        l.a.data.copy_(lo[n + ".lora_a"].to(l.a.device))
        l.b.data.copy_(lo[n + ".lora_b"].to(l.b.device))
    try:
        opt.load_state_dict(torch.load(F["opt"], map_location=dev))
    except Exception as e:
        log("optimizer state not reused:", str(e)[:120])
    log(f"carrying on from step {state['step']}")
sync_replica()


def save_all():
    torch.save(opt.state_dict(), F["opt"])
    save_file({n + s: getattr(l, s[-1]).detach().float().cpu().contiguous() for n, l in loras.items()
               for s in (".lora_a", ".lora_b")}, F["lora"], metadata={"rank": "16", "alpha": "32"})
    json.dump(state, open(F["state"], "w"))


def next_tasks():
    out = []
    for k, n in MIX.items():
        pool = TASKS[k]
        for _ in range(n):
            i = state["cur"].get(k, 0)
            out.append(pool[i % len(pool)])
            state["cur"][k] = i + 1
    return out


TRAIN_TOK = int(E("TRAIN_TOK", "4096"))


def logps(model, items):
    """Per-token log-probs of each completion under the model as it is set now; items: [(prompt ids, completion ids,
    the picture's inputs or None)]."""
    dev = next(model.parameters()).device
    pics = [x for _, _, x in items if x]
    items = [(p, c) for p, c, _ in items]
    ids = [p + c for p, c in items]
    L = max(map(len, ids))
    inp = torch.full((len(ids), L), tok.pad_token_id, dtype=torch.long)
    att = torch.zeros((len(ids), L), dtype=torch.long)
    for i, x in enumerate(ids):              # padded on the right: the model is causal, so real tokens never see it
        inp[i, :len(x)] = torch.tensor(x)
        att[i, :len(x)] = 1
    see = {}
    if pics:                                 # pictures come in the order of their rows; which tokens are pictures: M-RoPE
        see = {"pixel_values": torch.cat([x["pixel_values"] for x in pics]).to(dev),
               "image_grid_thw": torch.cat([x["image_grid_thw"] for x in pics]).to(dev),
               "mm_token_type_ids": (inp == model.config.image_token_id).int().to(dev)}
    with autocast(dev.type):
        hs = model.model(input_ids=inp.to(dev), attention_mask=att.to(dev), **see).last_hidden_state

    def head(h, c):
        with autocast(dev.type):
            lg = model.lm_head(h)
        lg = lg.float()
        return lg.gather(1, c[:, None])[:, 0] - torch.logsumexp(lg, -1)
    # the LM head on the completion's positions only, one row at a time and made again for the backward pass: with a
    # 248k vocabulary, 512 tokens of logits are 0.5 GB
    return [torch.utils.checkpoint.checkpoint(head, hs[i, len(p) - 1:len(p) + len(c) - 1], torch.tensor(c, device=dev),
                                              use_reentrant=False) for i, (p, c) in enumerate(items)]


def train_on(m, ls, batches, ntok):
    """Backward over batches of (prompt ids, completion ids, advantage, picture) on one GPU; returns the summed KL."""
    kl_sum, todo = 0.0, list(batches)
    m.train()
    while todo:
        mb = todo.pop(0)
        try:
            kl_sum += _train_batch(m, ls, mb, ntok)
        except torch.OutOfMemoryError:
            if len(mb) == 1:
                raise
            todo[:0] = [[x] for x in mb]
            oom = True
        else:
            oom = False
        if oom:                                      # out here, so the failed batch's memory is free to go
            torch.cuda.empty_cache()
            log(f"out of GPU memory on {len(mb)} sequences: one at a time")
    return kl_sum


def _train_batch(m, ls, mb, ntok):
    seqs = [(p, c, x) for p, c, _, x in mb]
    set_scale(ls, 0.0)
    with torch.no_grad():
        ref = logps(m, seqs)
    set_scale(ls, TRAIN_SCALE)
    loss, kl_sum = 0.0, 0.0
    for (p, c, adv, _), lp, rl in zip(mb, logps(m, seqs), ref):
        d = rl - lp
        kl = torch.exp(d) - d - 1
        kl_sum += kl.detach().sum().item()
        loss = loss + (-adv * lp + KL * kl).sum()
    # all of a batch's gradients or, when memory runs out on the way back, none: the retry would count some twice
    ps = [p for l in ls.values() for p in (l.a, l.b)]
    for p, g in zip(ps, torch.autograd.grad(scaler.scale(loss / ntok), ps, allow_unused=True)):
        if g is not None:
            p.grad = g if p.grad is None else p.grad + g
    return kl_sum


def in_batches(items):
    """Training batches of up to MB sequences of about the same length and up to TRAIN_TOK tokens, padding included."""
    out = []
    for x in sorted(items, key=lambda x: len(x[0]) + len(x[1])):       # so x is the longest of its batch
        if out and len(out[-1]) < MB and (len(out[-1]) + 1) * (len(x[0]) + len(x[1])) <= TRAIN_TOK:
            out[-1].append(x)
        else:
            out.append([x])
    return out


def backward_all(batches, ntok):
    """Every batch's gradients, summed on the first GPU; the second one takes about half."""
    global replica
    if replica is None or len(batches) < 2:
        return train_on(model, loras, batches, ntok)
    parts, load = ([], []), [0, 0]
    for mb in sorted(batches, key=lambda b: -len(b) * max(len(x[0]) + len(x[1]) for x in b)):
        g = load.index(min(load))
        parts[g].append(mb)
        load[g] += len(mb) * max(len(x[0]) + len(x[1]) for x in mb)
    rp = [p for n in loras for p in (rep_loras[n].a, rep_loras[n].b)]
    with ThreadPoolExecutor(1) as ex:
        b = ex.submit(train_on, replica, rep_loras, parts[1], ntok)
        kl = train_on(model, loras, parts[0], ntok)
        try:
            kl += b.result()
            for p0, p1 in zip(params, rp):
                if p1.grad is not None:
                    g = p1.grad.to(p0.device)
                    p0.grad = g if p0.grad is None else p0.grad + g
        except Exception as e:                       # its half again on the first GPU
            log("second GPU failed in training, its half is done on the first:", str(e)[:200])
            kl += train_on(model, loras, parts[1], ntok)
    for p in rp:
        p.grad = None
    return kl


pool = ThreadPoolExecutor(max(2, os.cpu_count() or 2))
last_save, last_up, stats = time.time(), time.time(), defaultdict(list)
while hours() < TRAIN_UNTIL and (not SMOKE or state["step"] < 2):
    t_step = time.time()
    # a step that takes more than 30 minutes is stuck: every thread's stack goes into the log (and up with it)
    faulthandler.dump_traceback_later(1800, file=LOGF)
    tasks = next_tasks()
    set_scale(loras, TRAIN_SCALE)
    if replica is not None:
        set_scale(rep_loras, TRAIN_SCALE)
    samples = [None] * len(tasks)
    by_len = defaultdict(list)
    for i, t in enumerate(tasks):
        by_len[(MAXNEW[t["kind"]], THINK[t["kind"]], "img" in t)].append(i)
    for (mx, think, _), idx in by_len.items():
        outs = sample_all([prompt_of(tasks[i], think) for i in idx], mx, GROUP, bs=N(4, 2))
        for i, o in zip(idx, outs):
            samples[i] = o
    t_gen = time.time() - t_step
    if ABSTAIN_R > 0 and IDK_ADD:
        for t, ss in zip(tasks, samples):
            if t["kind"] == "facts" and len(ss) > 1 and not any(fact_kind(s["text"], t["answers"]) == "abstain" for s in ss):
                ss[-1] = {"ids": IDK_IDS, "text": IDK, "done": True, "added": True}
    rewards = [list(pool.map(lambda s, t=t: score(t, s), ss)) for t, ss in zip(tasks, samples)]
    items = []                                     # (prompt ids, completion ids, advantage, picture inputs or None)
    for t, ss, rs in zip(tasks, samples, rewards):
        stats["r_" + t["kind"]] += [r for r, s in zip(rs, ss) if not s.get("added")]   # before the length term
        if t["kind"] == "facts":
            stats["idk"] += [fact_kind(s["text"], t["answers"]) == "abstain" for s in ss if not s.get("added")]
        rs = [after_length(t["kind"], r, len(s["ids"])) for r, s in zip(rs, ss)]
        mean = sum(rs) / len(rs)
        if max(rs) - min(rs) < 1e-6:
            stats["flat"].append(1)
            continue
        stats["flat"].append(0)
        if "img" in t:
            pic = encode([prompt_of(t, THINK[t["kind"]])], "cpu")
            pi = pic["input_ids"][0].tolist()
        else:
            pi, pic = tok(chat(t["msgs"], THINK[t["kind"]]), add_special_tokens=False)["input_ids"], None
        for s, r in zip(ss, rs):
            if s["ids"]:
                items.append((pi, s["ids"], r - mean, pic))
    for t, ss in zip(tasks, samples):
        stats["len"] += [len(s["ids"]) for s in ss if not s.get("added")]
        if t["kind"] in FREE:                          # is a kind with working getting longer?
            stats["n_" + t["kind"]] += [len(s["ids"]) for s in ss]
    t0 = time.time()
    if items:
        ntok = sum(len(c) for _, c, _, _ in items)
        kl_sum = backward_all(in_batches(items), ntok)
        step_lr = LR * min(1.0, (state["step"] + 1) / 10)
        for g in opt.param_groups:
            g["lr"] = step_lr
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(params, 1.0)
        scaler.step(opt)
        scaler.update()
        opt.zero_grad(set_to_none=True)
        sync_replica()
        stats["kl"].append(kl_sum / ntok)
    state["prompts"] = state.get("prompts", state["step"] * 8) + len(tasks)    # session 1 took 8 prompts a step
    state["step"] += 1
    stats["t_gen"].append(t_gen)
    stats["t_train"].append(time.time() - t0)
    if state["step"] % N(10, 1) == 0 or state["step"] <= 3:     # the first steps one by one: their timing
        mean = lambda v: sum(v) / max(1, len(v))
        log(f"step {state['step']}: reward " + " ".join(f"{k[2:]} {mean(v):.2f}" for k, v in sorted(stats.items()) if k.startswith("r_")) +
            f" | own I don't know {mean(stats['idk']):.0%} | no signal {mean(stats['flat']):.0%} | KL {mean(stats['kl']):.4f} | length {mean(stats['len']):.0f}"
            + "".join(f" {k[2:]} {mean(v):.0f}" for k, v in sorted(stats.items()) if k.startswith("n_")) +
            f" | {mean(stats['t_gen']):.0f} s sampling, {mean(stats['t_train']):.0f} s training per step")
        stats = defaultdict(list)
    if state["step"] % N(50, 2) == 0:            # how the held-out claims are going
        c = check_claims()
        log(f"step {state['step']}: held-out claims {c['right']}/{c['n']} (false rejected {c['false_rejected']}, "
            f"true confirmed {c['true_confirmed']})")
    if time.time() - last_save > 900:
        save_all()
        last_save = time.time()
    if time.time() - last_up > 2700:
        save_all()
        upload(["lora", "opt", "state", "log"], f"GRPO: step {state['step']}")
        last_up = time.time()
faulthandler.cancel_dump_traceback_later()
save_all()
log(f"training stopped at step {state['step']} ({state.get('prompts', state['step'] * 8)} prompts so far)")
upload(["lora", "opt", "state", "log"], f"GRPO: step {state['step']}")

# ---------------------------------------------------------------- check this session's LoRA, full and half strength
for tag, s in ((f"grpo_step{state['step']}", TRAIN_SCALE), (f"grpo_half_step{state['step']}", TRAIN_SCALE / 2)):
    if QUICK and tag.startswith("grpo_half"):
        break
    tag += "_quick" * QUICK
    if tag in results:
        continue
    if hours() > B - N(0.45, 0.02) and tag.startswith("grpo_half"):
        log("no time left for", tag)
        break
    scales(s)
    results[tag] = (check_quick if QUICK else check)(tag)
    save_results()
    upload(["results", "log"], f"GRPO: {tag} checked")
log("summary:", json.dumps({k: {t: (v[t]["right"], v[t]["n"]) for t in v} for k, v in results.items()}))
log("SESSION DONE. Run the notebook again to carry on training from this step.")
