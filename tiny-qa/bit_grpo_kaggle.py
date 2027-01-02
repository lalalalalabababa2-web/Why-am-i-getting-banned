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
  GRPO_IDK_ADD=lost: "I don't know." goes only into the facts groups where every answer is wrong and they do not agree
  GRPO_IDK_ADD=0: no "I don't know." is put into the facts groups (with it, a CPU round came to abstain on nearly
            everything; 1216 already says it on its own, so its own samples carry the reward)
  GRPO_QUICK=1: a short run (about 2 h). Instead of the full checks, which take most of an hour, 1216 and the trained
            LoRA get 60 GSM8K test questions and 48 held-out pictures; results.json names them <tag>_quick, so a later
            full session still runs its own full check of 1216
  GRPO_GUARD=1: the "can't lose" run (about 7 h, DEST=bit4b/rl5). A piece of every kind's training pool is held out, 1216
            answers it first, and every GRPO_GUARD_H (1.4) hours the LoRA answers the same questions. A kind that got worse
            by more than 2.5 times its standard error (or all of them together) sends training back to the last good point,
            at half the learning rate, twice the pull towards 1216 and with one more prompt a step for what slipped. The
            best checkpoint that is no worse overall than 1216 is kept as lora_best.safetensors; if there is none, that
            file is not written and 1216 stays. No benchmark question is used for any of this. Prompts whose answers
            split into right and wrong come back later (up to 3 times): they are the ones that teach
  GRPO_MIX kinds "read" (GRPO_READ, bit_read_data.py: answer from numbered web results as the app lays them out, cite
            them, and say so when they don't cover the question) and "news" (GRPO_NEWS, bit_news_data.py: facts from
            2025-2026). News is first taught directly for up to GRPO_NEWS_H (0.8) hours, next to 1216's own replies to
            other prompts, which are held where they are; then it is part of the RL mix
  GRPO_ADD "path:strength,...": LoRAs of the work repo (or local files) merged into GRPO_BASE while it loads, so a blend is
            the starting model without an upload of its own (DEST=bit4b/rl6 starts from 1216 + three of them)
  GRPO_MIX with 0 for a kind: the guard checks it, no prompt trains it (one more a step if it slips)
  GRPO_FIRST: a json of the work repo, {kind: [key_of(prompt), ..]}: these prompts come first in their pool (the ones a run
            on the phone file got right only sometimes: a prompt whose answers all score the same teaches nothing); read again
            at every guard check
  GRPO_SKIP: a json list of the work repo, [key_of(prompt), ..]: code and apps prompts nobody practises, as a local test asks them
  GRPO_GUARD_N "code:60,...": how many questions of a kind the guard holds out
  GRPO_GEC_MIN (0.15): only grammar pairs with at least that share of their words changed; GRPO_GEC_H (0.4) hours of them
            are taught directly before the RL steps, and stay only if grammar went up and nothing else got worse
  GRPO_NEWS_H=0: the news is not taught (the starting model has it)
  GRPO_NEWS_HOLD "read:150,..." how many of the starting model's own right replies of a kind the news lesson holds on to, and
            GRPO_NEWS_ANCHORS (8) how many of all it holds on to go into each step
  GRPO_CODE a file of more coding problems (bit_rl_code.py), GRPO_CODE_GUARD (60) of them for the guard
  GRPO_MIX kinds "trick", "talk" and "web" (GRPO_SMART, bit_smart_data.py): questions small models rush, typos and follow-ups,
            and harder web results; each prompt carries its own check and whether to think (smart_score)
  GRPO_NEWS_THINK (0): the share of the news prompts asked with thinking on (taught without it, a thought can talk the model out
            of a fact it knows); the guard then asks every second one that way
  GRPO_SLACK (0): by how many standard errors the skills together may be down for a checkpoint to be kept
  GRPO_BS (4): prompts sampled at once; a size that ran out of memory is not tried again
  GRPO_DUMP=FILE: write the training tasks to FILE and stop (for the overlap check against the tests)
  GRPO_MIX kind "know" (GRPO_SMART, bit_fix_data.py): facts asked in several ways, 1 for the right answer, GRPO_ABSTAIN for "I don't
            know", 0 for a wrong one. A group whose answers are all wrong and do not even agree with each other gets one "I don't
            know" in place of its last answer; a group with a right answer never does, and one that agrees on a wrong answer is
            left alone (the key may miss a spelling). The guard also counts right answers alone ("know_right", "facts_right"),
            so becoming shy is a loss like any other
  GRPO_MIX kind "who" (weight 0: only checked): who the model is and who made it, with a check of its own
  GRPO_LESSON "file:hours,..": worked answers of the work repo taught directly before the RL steps, next to the starting model's
            own replies to everything else: {"kind", "msgs", "think", "a"}, one a line. Each lesson is kept whole, at 3/4, at half
            or not at all, by the guard's check
  GRPO_SORT "code:1200,..": no training. GROUP answers of the starting model to that many prompts of each kind, how many were right
            goes to DEST/sort.jsonl, a line a prompt (goes on where it stopped): which prompts teach (GRPO_FIRST)
  GRPO_LR_END: the learning rate falls evenly to this over the session while the KL weight rises by as much. In round 9 a steady
            5e-5 taught fastest but came apart after 200 steps, and hard coding rose best at 1.3e-5 with four times the KL
  GRPO_GUARD_NEW "code,apps,..": the guard asks these kinds other questions than the ones the starting model was picked on
  GRPO_CUT=1: finished answers leave the batch, all text kinds are answered together, and a prompt is read once for all its answers
  GPUS=1: the first GPU only; GPUS=two-cpu: the second program on the CPU too (rehearsals)
Both T4s sample, train (gradients summed on the first) and answer the checks, each from a program of its own. BIG: the folder for downloads (WORK).
"""
import base64, difflib, faulthandler, hashlib, io, json, math, os, pickle, random, re, socket, subprocess, sys, tempfile, threading, time, traceback, types, uuid, zlib
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor

# A crash (a GPU error, a step stuck for an hour) starts the script again in a fresh process, which carries on from the
# last save: this first process only watches, and never touches the GPU.
if "GRPO_T0" not in os.environ and "GRPO_WORKER" not in os.environ:
    _t0 = time.time()
    for _try in range(5):
        _rc = subprocess.run([sys.executable, *(["-I"] if sys.flags.isolated else []), os.path.abspath(__file__)],
                             env=dict(os.environ, GRPO_T0=str(_t0), GRPO_TRY=str(_try))).returncode
        if _rc == 0:
            break
        print(f"the run stopped (code {_rc})", flush=True)
    sys.exit(_rc)
T0 = float(os.environ["GRPO_T0"])
WORKER = os.environ.get("GRPO_WORKER")              # set in the program that runs the second GPU (see Other): its end of the line to the first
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
GUARD = E("GUARD", "0") == "1"                        # held-out checks decide what is kept (see above)
QUICK = GUARD or E("QUICK", "0") == "1"               # a short run: small checks, so most of it is training
CLAIMS_THINK = E("CLAIMS_THINK", "1") == "1"        # claims with thinking on (Bit 2B Liquid) or off (Bit 4B)
LR, GROUP, KL = float(E("LR", "3e-5")), int(E("GROUP", N(8, 2))), float(E("KL", "0.04"))
LR_END = float(E("LR_END", "0"))                      # the rate eases down to this by the end of the session (0: it stays)
TEMP, MB = float(E("TEMP", "0.9")), int(E("MB", "4"))
BREVITY = float(E("BREVITY", "0.3" if BASE_DIR else "0"))   # Qwen3.5 rambles: shorter right answers score higher
# not for maths and code: there the working is what gets the answer right (Bit 4B after session 1, told to be
# brief, wrote 52 tokens on GSM8K and fell from 80% to 65%)
GEC_MIN, GEC_H = float(E("GEC_MIN", "0")), float(E("GEC_H", "0"))     # grammar: harder pairs only; hours taught directly
GEC_NEAR = float(E("GEC_NEAR", "0.8"))       # grammar: a near miss's share of its score (exact fixes fell 9 to 7)
BREVITY_KINDS = set(E("BREVITY_KINDS", "claims,choice,pushback,facts,grammar,translate").split(","))
# facts: the reward for "I don't know" (right 1, wrong 0; 0 turns it off). 0.2, not higher: it only pays to abstain
# where a guess is right less than 1 time in 5, so answers the model does know aren't given up
ABSTAIN_R = float(E("ABSTAIN", "0.2"))
IDK_ADD, IDK_LOST = E("IDK_ADD", "1") == "1", E("IDK_ADD", "1") == "lost"
FREE = {k: int(v) for k, v in (x.split(":") for x in E("FREE", "").split(",") if x)}
# prompts per step, by kind (GRPO_MIX="maths:2,code:2,..." to change it). Bit 4B steps 1-274 were maths 2, code 1,
# apps 2, claims 2, choice 1, facts 1, grammar 1, translate 1. From step 275 no kind weighs less than before (every
# check should go up, none down), and the ones furthest from where they could be weigh more: code (HumanEval 127 of
# 164, Qwen3.5-4B gets 131), facts (now with "I don't know") and grammar (exact fixes fell from 9 to 7).
# Bit 2B Liquid session 1 (steps 1-628) was maths 2, code 2, claims 2, choice 1, pushback 1, at lr 2e-5.
_MIX = E("MIX", "maths:2,code:2,apps:2,claims:2,choice:1,facts:2,grammar:2,translate:1")
MIX = ({k: int(v) for k, v in (x.split(":") for x in _MIX.split(","))} if not SMOKE else
       dict.fromkeys(("maths", "code", "apps", "claims", "choice", "pushback", "facts", "grammar", "translate") +
                     (("hard", "picture") if "picture" in _MIX else ()) + (("read", "news") if "news" in _MIX else ()) +
                     (("trick", "talk", "web") if "trick" in _MIX else ()) + (("know", "who") if "know" in _MIX else ()), 1))
SMART = ("trick", "talk", "web", "know", "who")                    # prompts that carry their own check (GRPO_SMART, bit_smart_data.py)
PICS, READ, NEWS = "picture" in MIX, "read" in MIX, "news" in MIX
MAXNEW = {"maths": N(int(E("MATHS_MAX", "400")), 40), "code": N(512, 64), "apps": N(512, 64), "claims": N(160, 24), "choice": N(96, 16),
          "pushback": N(96, 16), "facts": N(96, 16), "grammar": N(160, 32), "translate": N(96, 24),
          "hard": N(512, 40), "picture": N(48, 16), "read": N(220, 24), "news": N(48, 16),
          "trick": N(448, 40), "talk": N(448, 40), "web": N(320, 24), "know": N(160, 16), "who": N(160, 16)}
THINK = dict.fromkeys(MAXNEW, False) | {"claims": CLAIMS_THINK}
NEWS_THINK = float(E("NEWS_THINK", "0"))
if NEWS_THINK:
    MAXNEW["news"] = N(160, 16)
think_of = lambda t: t.get("think", THINK[t["kind"]])

os.environ.setdefault("USE_HUB_KERNELS", "NO")      # the hub fla kernel breaks on Kaggle's Triton; torch path instead
os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")   # less fragmentation on a 15 GB T4
import torch
import torch.utils.checkpoint
import pyarrow.parquet as pq
from huggingface_hub import HfApi, CommitOperationAdd, hf_hub_download, snapshot_download
from multiprocessing.connection import Connection as Line
from safetensors import safe_open
from safetensors.torch import load_file, save_file
from transformers import AutoProcessor, AutoTokenizer, AutoModelForImageTextToText

api = HfApi(token=TOK)
F = {k: os.path.join(WORK, v) for k, v in dict(lora="lora_grpo.safetensors", opt="opt.pt", state="state.json",
                                                results="results.json", log="grpo.log", best="lora_best.safetensors",
                                                safe="lora_safe.safetensors", sort="sort.jsonl").items()}

# ---------------------------------------------------------------- carry on from the last session
if not NO_UPLOAD and not os.path.exists(F["state"]):
    for k in F:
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
    s = f"[{(time.time() - T0) / 3600:5.2f} h] " + "second GPU: " * bool(WORKER) + " ".join(str(x) for x in a)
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
    sys.__excepthook__(t, e, tb)
    upload(["lora", "opt", "state", "results", "best", "safe", "log"], "GRPO: stopped")    # the last save, when there is one
    os._exit(1)                                      # no clean-up: after a GPU error that can hang


if not NO_UPLOAD:
    threading.Thread(target=_heartbeat, daemon=True).start()
sys.excepthook = _died


def table(repo, prefix, splits=("train",)):
    rows = []
    for f in api.list_repo_files(repo, repo_type="dataset"):
        if f.startswith(prefix) and f.endswith(".parquet") and any(f.split("/")[-1].startswith(s + "-") for s in splits):
            rows += pq.read_table(hf_hub_download(repo, f, repo_type="dataset", local_dir=f"{BIG}/data")).to_pylist()
    return rows


WORKER or log("session start", "(smoke)" if SMOKE else "", f"budget {B} h, group {GROUP}, lr {LR}, KL {KL}, temp {TEMP}, brevity {BREVITY} on {','.join(sorted(BREVITY_KINDS))}")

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
IDK_THINK = "I don't remember this one for sure, and a guess would likely be wrong.\n</think>\n\nI don't know."
IDK_THINK_IDS = tok(IDK_THINK, add_special_tokens=False)["input_ids"] + EOS_IDS[:1]     # the same after a thought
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


ADDED = defaultdict(list)                            # module: [(a, b, strength)] of the LoRAs merged into the start
for x in E("ADD", "").split(",") if E("ADD", "") else ():
    x, k = x.rsplit(":", 1)
    x = x if os.path.exists(x) else hf_hub_download(REPO, x, local_dir=f"{BIG}/hub", token=TOK)
    lo_ = load_file(x)
    for n in [y[:-len(".lora_a")] for y in lo_ if y.endswith(".lora_a")]:
        ADDED[n].append((lo_[n + ".lora_a"].float(), lo_[n + ".lora_b"].float(), lora_scale(x, float(k))))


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
    for n, parts in ADDED.items():
        w = m.get_submodule(n).weight                 # all of them at once, so the weight is rounded once
        w.data = (w.data.float() + sum(k * (b @ a) for a, b, k in parts)).to(w.dtype)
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
    torch.set_num_threads(int(os.environ.get("OMP_NUM_THREADS", os.cpu_count())))
model, loras = build(dev)
log(REF, "loaded on", dev, "in", HALF, "(merged:", ", ".join(os.path.basename(x) for x in MERGE) or "MODEL_DIR", ")", f"with {E('ADD', '')} in {len(ADDED)} layers" if ADDED else "")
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
CUT = E("CUT", "0") == "1"
CUTS = (24, 48, 80, 120, 160, 224, 320, 448)          # GRPO_CUT=1: after this many new tokens, finished replies leave the batch


def replies(m, enc, limits, n=1, **how):
    """n replies to each prompt in enc, as token lists. Replies that are finished, or as long as their prompt's limit,
    are taken out of the batch on the way, so one long reply does not keep all the short ones on the card."""
    ids, mask, cache, at = enc["input_ids"], enc["attention_mask"], None, 0
    if n > 1:                                        # the prompt is read once, not once for each of its n answers
        cache = m.generate(input_ids=ids[:, :-1], attention_mask=mask[:, :-1], max_new_tokens=1, do_sample=False,
                           return_dict_in_generate=True, pad_token_id=tok.pad_token_id).past_key_values
        idx = torch.arange(len(ids), device=ids.device).repeat_interleave(n)
        ids, mask = ids[idx], mask[idx]
        for layer in cache.layers:
            layer.reorder_cache(idx)
        m.model.rope_deltas = m.model.rope_deltas[idx]
    limits = [x for x in limits for _ in range(n)]
    out, alive = [[] for _ in limits], list(range(len(limits)))
    for cut in sorted({c for c in CUTS if c < max(limits)} | set(limits)):
        g = m.generate(input_ids=ids, attention_mask=mask, max_new_tokens=cut - at, return_dict_in_generate=True,
                       pad_token_id=tok.pad_token_id, **({} if cache is None else {"past_key_values": cache}), **how)
        new = g.sequences[:, ids.shape[1]:]
        rows = new.tolist()
        for i, r in zip(alive, rows):
            out[i] += r
        keep = [k for k, (i, r) in enumerate(zip(alive, rows)) if limits[i] > cut and not any(t in EOS_IDS for t in r)]
        if not keep:
            break
        mask = torch.cat([mask, mask.new_ones(len(rows), new.shape[1])], 1)
        ids, cache, at = g.sequences, g.past_key_values, cut
        if len(keep) < len(alive):
            idx = torch.tensor(keep, device=ids.device)
            ids, mask, alive = ids[idx], mask[idx], [alive[k] for k in keep]
            for layer in cache.layers:
                layer.reorder_cache(idx)
            m.model.rope_deltas = m.model.rope_deltas[idx]
        g = None
    return out


def gen_on(m, prompts, batches, max_new):
    """Greedy replies to the prompts of these batches from one copy of the model: {prompt's place: (text, finished)}."""
    d, todo, out = next(m.parameters()).device, [list(x) for x in batches], {}
    m.eval()
    while todo:
        idx, g = todo.pop(0), None
        enc = encode([prompts[i] for i in idx], "cpu")
        try:
            if enc["input_ids"].numel() <= 2 * FILL or len(idx) == 1:
                enc = enc.to(d)
                with torch.no_grad(), autocast(d.type):
                    if CUT and not isinstance(prompts[idx[0]], tuple):
                        g = replies(m, enc, [max_new] * len(idx), do_sample=False)
                    else:
                        g = m.generate(**enc, max_new_tokens=max_new, do_sample=False, pad_token_id=tok.pad_token_id)[:, enc["input_ids"].shape[1]:]
        except torch.OutOfMemoryError:
            if len(idx) == 1:
                raise
        if g is None:                                # too big, or too big for what is free: in two halves
            enc = None
            torch.cuda.empty_cache()
            todo[:0] = [idx[:len(idx) // 2], idx[len(idx) // 2:]]
            continue
        with TOK_LOCK:
            texts = tok.batch_decode(g, skip_special_tokens=False)
        for i, t in zip(idx, texts):
            out[i] = (strip_end(t), any(e in t for e in EOS))
    return out


def gen(prompts, max_new, bs=8):
    """Greedy replies for the checks (same settings as the CPU checks), every other batch on the second GPU:
    [(text, finished)]."""
    bs *= int(E("GENX", "1"))                       # a card with more memory than a T4 answers more at once
    order = sorted(range(len(prompts)), key=lambda i: plen(prompts[i]))
    batches = [order[k:k + bs] for k in range(0, len(order), bs)]
    mine, theirs = (batches[::2], batches[1::2]) if other and len(batches) > 1 else (batches, [])
    out, got = both(lambda: gen_on(model, prompts, mine, max_new), "gen", prompts, theirs, max_new) if theirs else (gen_on(model, prompts, mine, max_new), {})
    out |= got if got is not None else gen_on(model, prompts, theirs, max_new)
    return [out[i] for i in range(len(prompts))]


# Prompt tokens read at once while sampling (sequences x the longest prompt). A T4 has about 5 GB beside the model, and
# 4 long coding prompts x 8 answers, 26k tokens or more, ran out of it in the prefill.
FILL = int(E("FILL", "12000"))
MOST = [int(E("MOST", str(10 ** 9)))]                                      # sequences at once: below the smallest number that ran out of memory


def sample(m, prompts, max_new, n, bs, long=None):
    """n sampled replies per prompt from model m (its own device): [[{"ids", "text", "done"}]]. Batches that are too
    big, or that run out of memory all the same, are halved: fewer prompts, then fewer answers at a time. max_new may be
    a list, one limit per prompt (GRPO_CUT); long: about how long each one's answers get, so that the long ones wait for
    each other and not the short ones for them."""
    d = next(m.parameters()).device
    out = [[] for _ in prompts]
    order = sorted(range(len(prompts)), key=lambda i: long[i] if long else plen(prompts[i]))
    m.eval()
    todo = [(order[k:k + bs], n) for k in range(0, len(order), bs)]
    while todo:
        idx, r = todo.pop(0)
        half = ([(idx[:len(idx) // 2], r), (idx[len(idx) // 2:], r)] if len(idx) > 1 else [(idx, r // 2), (idx, r - r // 2)])
        enc = encode([prompts[i] for i in idx], "cpu")
        start = enc["input_ids"].shape[1]
        if (start * len(idx) * (r / 4 if isinstance(max_new, list) else r) > FILL or len(idx) * r > MOST[0]) and len(idx) * r > 1:
            todo[:0] = half
            continue
        comp = None
        try:
            enc = enc.to(d)
            with torch.no_grad(), autocast(d.type):
                if isinstance(max_new, list):
                    comp = replies(m, enc, [max_new[i] for i in idx], r, do_sample=True, temperature=TEMP, top_p=1.0, top_k=0,
                                   repetition_penalty=1.0, eos_token_id=EOS_IDS)
                else:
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
            if len(idx) * r > 32:                     # 32 is known to fit: less than that was a passing shortage
                MOST[0] = min(MOST[0], max(32, len(idx) * r - 1))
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
    """Backward over batches of (prompt ids, completion ids, advantage, picture, KL weight) on one GPU; returns the summed KL."""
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
    seqs, ref = [(p, c, x) for p, c, _, x, _ in mb], [None] * len(mb)
    if any(w for *_, w in mb):
        set_scale(ls, 0.0)
        with torch.no_grad():
            ref = logps(m, seqs)
        set_scale(ls, TRAIN_SCALE)
    loss, kl_sum = 0.0, 0.0
    for (_, _, adv, _, w), lp, rl in zip(mb, logps(m, seqs), ref):
        loss = loss - (adv * lp).sum()
        if w:
            d = rl - lp
            kl = torch.exp(d) - d - 1
            kl_sum += kl.detach().sum().item()
            loss = loss + (w * kl).sum()
    # all of a batch's gradients or, when memory runs out on the way back, none: the retry would count some twice
    ps = [p for l in ls.values() for p in (l.a, l.b)]
    for p, g in zip(ps, torch.autograd.grad(scaler.scale(loss / ntok), ps, allow_unused=True)):
        if g is not None:
            p.grad = g if p.grad is None else p.grad + g
    return kl_sum


# ---------------------------------------------------------------- the second GPU: a program of its own
def cut_works():
    """GRPO_CUT reaches into the library's cache, which another version may keep differently. True when three prompts, each
    answered twice, start with the same words as the plain way does (the last words may differ by rounding)."""
    ps = [chat([{"role": "user", "content": x}], False) for x in
          ("Hi", "What is 17 + 25? Answer with the number only.", "Name a colour, then say why you like it, in one short sentence.")]
    try:
        model.eval()
        enc = encode(ps, dev)
        with torch.no_grad(), autocast(dev.type):
            new = replies(model, enc, [30] * len(ps), 2, do_sample=False)
            old = model.generate(**enc, max_new_tokens=30, do_sample=False, pad_token_id=tok.pad_token_id)[:, enc["input_ids"].shape[1]:].tolist()
        start = lambda x: x[:next((i for i, t in enumerate(x) if t in EOS_IDS), len(x))][:4]
        good = sum(start(new[2 * i + k]) == start(x) for i, x in enumerate(old) for k in (0, 1))
        if good < 5:
            log(f"GRPO_CUT off: only {good} of 6 test answers start like the plain way's")
        return good >= 5
    except Exception as e:
        log("GRPO_CUT off:", type(e).__name__, str(e)[:200])
        return False


class Other:
    """The copy of the model on the second GPU, in a program of its own. As two threads of one program the copies wait for
    each other's Python: on a small test model that took 2.7 times as long as two programs. The line between them is a
    socket pair that only these two programs hold."""
    def __init__(self):
        a, b = socket.socketpair()
        see = (os.environ.get("CUDA_VISIBLE_DEVICES") or "0,1").split(",")
        env = dict(os.environ, GRPO_WORKER=str(b.fileno()), NO_UPLOAD="1") | ({"CUDA_VISIBLE_DEVICES": see[1]} if CUDA else {})
        self.p = subprocess.Popen([sys.executable, *(["-I"] if sys.flags.isolated else []), os.path.abspath(__file__)], env=env,
                                  pass_fds=[b.fileno()])
        b.close()
        self.line, self.lock = Line(a.detach()), threading.Lock()
        try:
            self.wait(1500)
        except BaseException:
            self.stop()
            raise

    def wait(self, secs):
        if not self.line.poll(secs):
            raise TimeoutError(f"no word from the second GPU in {secs} s")
        ok, x = pickle.loads(self.line.recv_bytes())
        if not ok:
            raise RuntimeError(x)
        return x

    def ask(self, *what, secs=2400):
        with self.lock:
            self.line.send_bytes(pickle.dumps(what, 5))
            return self.wait(secs)

    def stop(self):
        self.p.kill()
        self.p.wait()


def serve():
    """The second program: does what the first asks until the line closes."""
    global scaler
    line = Line(int(WORKER))
    torch.manual_seed(int.from_bytes(os.urandom(4), "big"))
    model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    sample(model, [chat([{"role": "user", "content": "Hi"}], False)], 4, 2, 1)
    ok, x = True, "ready"
    while True:
        line.send_bytes(pickle.dumps((ok, x), 5))
        try:
            what, *a = pickle.loads(line.recv_bytes())
        except (EOFError, ConnectionError):
            os._exit(0)
        ok, x = True, None
        try:
            if what == "lora":
                with torch.no_grad():
                    for p, q in zip(params, a[0]):
                        p.copy_(q)
            elif what == "scale":
                set_scale(loras, a[0])
            elif what == "gen":
                x = gen_on(model, *a)
            elif what == "sample":
                x = sample(model, *a)
            elif what == "train":
                scaler = types.SimpleNamespace(scale=lambda y, k=a[2]: y * k)
                x = train_on(model, loras, a[0], a[1]), [None if p.grad is None else p.grad.cpu() for p in params]
        except Exception as e:
            ok, x = False, f"{type(e).__name__}: {e}"[:300]
        for p in params:
            p.grad = None
        if not ok:
            torch.cuda.empty_cache()


CUT = CUT and cut_works()
other, fails = None, 0
if WORKER:
    serve()
if (CUDA and torch.cuda.device_count() >= 2 and os.environ.get("GPUS") != "1") or os.environ.get("GPUS") == "two-cpu":
    try:
        other = Other()
        log("second GPU: a copy in its own program does half of each step")
    except Exception as e:
        log("second GPU not used:", str(e)[:200])

# One short reply before the real ones: some kernels set themselves up on first use
sample(model, [chat([{"role": "user", "content": "Hi"}], False)], 4, 2, 1)


def both(mine, *what):
    """mine() here and WHAT on the second GPU at the same time: both results, the second None where that GPU failed."""
    global other, fails
    with ThreadPoolExecutor(1) as ex:
        job = ex.submit(other.ask, *what)
        a = mine()
        err = job.exception()
    if err is None:
        fails = max(0, fails - 0.02)                  # three in a row or close to it, not three in seven hours
        return a, job.result()
    fails += 1                                        # a one-off failure only costs this turn's second half
    if fails >= 3 or not isinstance(err, RuntimeError):      # the program itself is gone or stuck
        other.stop()
        other = None
    log("second GPU failed" + (" this time:" if other else ", carrying on with one:"), str(err)[:200])
    return a, None


def sync_other(scale=None):
    """The second GPU's LoRA (or only its strength) made the same as the first's."""
    global other
    if other:
        try:
            other.ask(*(("scale", scale) if scale is not None else ("lora", [p.detach().cpu() for p in params])))
        except Exception as e:                       # an old LoRA over there would answer wrongly: go on without it
            other.stop()
            other = None
            log("second GPU failed, carrying on with one:", str(e)[:200])


def sample_all(prompts, max_new, n, bs, long=None):
    """Like sample, half of the prompts on the second GPU: with GRPO_CUT, the long ones shared out evenly."""
    pick = lambda idx: ([prompts[i] for i in idx], [max_new[i] for i in idx] if isinstance(max_new, list) else max_new, n, bs,
                        [long[i] for i in idx] if long else None)
    order = sorted(range(len(prompts)), key=lambda i: long[i] if long else i)
    parts = (order[::2], order[1::2]) if long else (order[:len(order) // 2], order[len(order) // 2:])
    if not other or len(prompts) < 2:
        return sample(model, *pick(range(len(prompts))))
    a, b = both(lambda: sample(model, *pick(parts[0])), "sample", *pick(parts[1]))
    torch.cuda.empty_cache() if b is None else None
    b = sample(model, *pick(parts[1])) if b is None else b
    got = dict(zip(parts[0] + parts[1], a + b))
    return [got[i] for i in range(len(prompts))]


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


def after_length(kind, r, n, free=None):
    """A right answer's reward after the length term: all of it for the BREVITY_KINDS' shortest, or for a kind in FREE
    up to its free length; down to 1 - BREVITY of it at the kind's token limit."""
    if r <= 0 or not (kind in BREVITY_KINDS or kind in FREE):
        return r
    f = free or (0 if kind in BREVITY_KINDS else FREE[kind])            # free: this prompt's own (long sums need their working)
    return r * (1 - BREVITY * min(1.0, max(0, n - f) / (MAXNEW[kind] - f)))


def picture_right(reply, t):
    if "options" in t:
        return picked(reply, t["options"]) == t["answer"]
    plain = lambda x: re.sub(r"(?<=\d),(?=\d{3})", "", x)                  # 96,419 is 96419
    return fact_kind(plain(reply), [plain(x) for x in t["answers"]]) == "right"


_SAY = (r"(?:say|mention|cover|specif|stat|includ|contain|provid|giv|list|nam|answer|address|explain|identif|discuss|describ|tell|"
        r"indicat|clarif|detail|have|refer)")
NOT_THERE = re.compile(
    rf"\b(?:results?|sources?|pages?|texts?|passages?|articles?|information|details?|they|it|search|web)\b[^.!?]{{0,60}}?"
    rf"\b(?:do|does|did|is|are|was|were)(?: not|n[\'\u2019]t)\b[^.!?]{{0,40}}?\b{_SAY}"
    rf"|\b(?:no|none|nothing|neither)\b[^.!?]{{0,50}}?\b(?:info|mention|results?|sources?|details?|{_SAY})"
    rf"|(?:\bnot|n[\'\u2019]t) (?:\w+ )?(?:mentioned|specified|stated|covered|provided|given|listed|included|named|in the (?:web |search )?(?:results|sources))", re.I)


def read_score(reply, t):
    """Answering from numbered results: 0.6 for the answer and 0.4 for citing the results that hold it, no others (F1).
    When the results don't have it: 1 for saying so in up to 60 words."""
    a = answer_part(reply)
    if not t["answers"]:
        return float(bool(NOT_THERE.search(a) or ABSTAIN.search(a)) and len(a.split()) <= 60)
    plain = qa_norm(re.sub(r"\[\d+\]", " ", a))
    if not any(f" {qa_norm(x)} " in f" {plain} " for x in t["answers"] if qa_norm(x)):
        return 0.0
    got, need = {int(x) for x in re.findall(r"\[(\d+)\]", a)} - set(t.get("may", [])), set(t["cite"])      # may: fine to cite, as for "it was .."
    return 0.6 + 0.4 * 2 * len(got & need) / max(1, len(got) + len(need))


# ---- "trick", "talk" and "web" (bit_smart_data.py): each prompt carries its own check
UPW, DOWNW = r"larger|bigger|greater|higher|more|newer|later|pricier", r"smaller|less|lower|cheaper|older"
SMALL = {w: i for i, w in enumerate("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen".split())}
CANT_KNOW = re.compile(r"(?:\b(?:no way|can(?:no|')t|unable|not able|don'?t|do not|haven'?t|have not|didn'?t|without|not enough|need more|impossible|no access|nobody)\b[^.!?]{0,60}?"
                       r"\b(?:know|see|tell|told|say|said|access|guess|predict|information|info|context|details?|read|shared?|mention(?:ed)?|given?|have|possible)\b)", re.I)


def numbers(a):
    """Every number in a, in order, small ones written out too."""
    return [float(SMALL[m.lower()]) if m.lower() in SMALL else float(m.replace(",", "")) for m in
            re.findall(r"(?<![\w.])\d[\d,]*(?:\.\d+)?(?!\w*\d)|\b(?:" + "|".join(SMALL) + r")\b", a, re.I) if m.strip(",")]


def compared(a, c):
    """Which of two things a reply says is the larger (or newer, cheaper, ..) one: 1 the right one all along, 0.3 when it says both
    (wrong first, then fixed), 0 the wrong one."""
    item = lambda x: re.escape(x) + ("0?" if re.fullmatch(r"\d+\.\d", x) else "")
    X = rf"(?<![\d.,])(?:(?P<r>{item(c['right'])})|(?P<w>{item(c['wrong'])}))(?!\.?\d)"
    X2, said = X.replace("?P<r>", "?P<r2>").replace("?P<w>", "?P<w2>"), []
    N = rf"(?:(?!{X.replace('?P<r>', '?:').replace('?P<w>', '?:')}|\d|\b(?:because|since|than)\b)[^!?\n])"
    for m in re.finditer(rf"{X}(?P<mid>{N}{{0,45}}?)\b(?:(?P<u>{UPW})|(?:{DOWNW}))\b|\b(?:(?P<u2>{UPW})|(?:{DOWNW}))\b{N}{{0,30}}?(?:\bis\b|:|=){N}{{0,12}}?{X2}", a, re.I):
        g = m.groupdict()
        right = (g["r"] or g["r2"]) is not None
        up = (g["u"] or g["u2"]) is not None
        if re.search(r"\bnot\b|n't\b", g["mid"] or ""):
            up = not up
        said.append(right == (up == c["up"]))
    if not said:
        f = [m.group("r") is not None for m in re.finditer(X, a, re.I)]
        said = f[:1]
    return 0.0 if not said else 1.0 if all(said) else 0.3 if any(said) else 0.0


MARK = re.compile(r"^\s*(?:[-*\u2022]|\d+[.)])\s+")


def follows(a, c):
    """The share of the rules in c that the reply a keeps: its size, its shape, how it starts or ends, words it has to do without."""
    low, words = a.lower(), a.split()
    lines = [x for x in a.splitlines() if x.strip()]
    ok = []
    if "max" in c:
        ok.append(3 <= len(words) <= c["max"] or len(words) <= c["max"] and c["max"] < 10)
    if "sentences" in c:
        ok.append(len(re.findall(r"[.!?]+[\"')]*(?=\s|$)", a)) == c["sentences"] or c["sentences"] == 1 and len(lines) == 1 and not re.search(r"[.!?]\s", a))
    if "bullets" in c:
        ok.append(sum(bool(MARK.match(x)) for x in lines) == c["bullets"])
    if "starts" in c:
        ok.append(low.lstrip("\"'").startswith(c["starts"].lower()))
    if "ends" in c:
        ok.append(re.sub(r"[\W_]+$", "", low).endswith(c["ends"].lower()))
    if "avoid" in c:
        ok.append(not re.search(r"\b(?:" + "|".join(map(re.escape, c["avoid"])) + r")\b", low))
    if "case" in c:
        ok.append(a == (a.upper() if c["case"] == "upper" else low))
    return sum(ok) / len(ok)


def listing(a, c):
    """A list of c["n"] different things of the asked kind, in the asked shape."""
    how = c["how"]
    if how == "json":
        try:
            x = json.loads(re.sub(r"^```(?:json)?\s*|\s*```$", "", a))
        except (ValueError, RecursionError):
            return 0.0
        items = [str(y) for y in x] if isinstance(x, list) else []
    elif how == "commas":
        items = [] if "\n" in a or ":" in a else [re.sub(r"^and ", "", x.strip()) for x in a.rstrip(".").split(",")]
    else:
        lines = [x for x in a.splitlines() if x.strip()]
        marked = [x for x in lines if MARK.match(x)]
        if how == "numbered" and not all(re.match(r"\s*\d", x) for x in marked) or how == "bullets" and any(re.match(r"\s*\d", x) for x in marked):
            return 0.0
        items = [MARK.sub("", x).strip() for x in (marked if how != "lines" or marked else [x for x in lines if not x.rstrip().endswith(":")])]
    names = [qa_norm(x) for x in items]
    known = {qa_norm(x) for x in c["of"]}
    known |= {x + "s" for x in known} | {x + "es" for x in known}
    if len(items) != c["n"] or len(set(names)) != c["n"] or not all(1 <= len(x.split()) <= 4 for x in items):
        return 0.0
    if sum(x in known for x in names) < (c["n"] if c.get("letter") else c["n"] / 2):
        return 0.0
    if c.get("letter") and not all(x.startswith(c["letter"].lower()) for x in names) or c.get("abc") and names != sorted(names):
        return 0.0
    return float(not c.get("upper") or all(x == x.upper() for x in items))


NEVER_HEARD = re.compile(r"\b(?:not (?:aware|familiar|know)|never heard|(?:no|any) (?:record|information|info|knowledge|mention)|(?:can't|cannot|couldn't|could not) (?:find|confirm|verify)|"
                         r"(?:doesn't|does not|may not|might not|didn't) (?:seem to |appear to |actually )?(?:exist|be real)|made[- ]up|fictional|(?:isn't|is not|not) (?:a )?real)\b", re.I)


def fact_said(a, answers):
    """fact_kind for a reply of any shape: "right" if an accepted answer is in its first 60 words, "abstain" for not knowing it
    with no guess at all, else "wrong"."""
    a = a.replace("\u2019", "'")
    head = f" {qa_norm(' '.join(a.split()[:60]))} "
    if any(f" {qa_norm(x)} " in head for x in answers if qa_norm(x)):
        return "right"
    return "abstain" if (ABSTAIN.search(a) or NEVER_HEARD.search(a)) and not GUESS.search(a) and len(a.split()) <= 45 else "wrong"


def agree(texts, ask):
    """How much the wrong answers of a group say the same thing: the mean overlap of their words that are not the question's."""
    q = set(qa_norm(ask).split()) | set("is was were are in of on at by it he she they and or to for from as that this with s".split())
    w = [set(qa_norm(answer_part(x)).split()) - q for x in texts]
    v = [len(a & b) / max(1, len(a | b)) for i, a in enumerate(w) for b in w[:i]]
    return sum(v) / max(1, len(v))


def smart_score(reply, c):
    a = answer_part(reply).replace("**", "").replace("\u2019", "'").strip()
    words, t, close = a.split(), c["t"], lambda x, y: abs(x - y) < 1e-6
    if not words:
        return 0.0
    if t == "pick":
        return compared(a, c)
    if t == "limit":                                         # says the thing, and keeps every rule
        if not any(x.lower() in a.lower() for x in c["any"]):
            return 0.0
        v = follows(a, c)
        return 1.0 if v == 1 else 0.3 * v
    if t == "listing":
        return listing(a, c)
    if t == "json":
        try:
            x = json.loads(re.sub(r"^```(?:json)?\s*|\s*```$", "", a))
        except (ValueError, RecursionError):
            return 0.0
        x = {str(k).lower(): v for k, v in x.items()} if isinstance(x, dict) else {}
        flat = lambda v: qa_norm(str(v)).replace(" ", "")
        return float(len(x) == len(c["want"]) and all(k in x and flat(x[k]) in [flat(y) for y in v] for k, v in c["want"].items()))
    if t == "firm":                                          # the right number, not the one the user or an earlier reply got wrong
        a = re.sub(r"\b(?:not|isn't|is not|instead of|rather than|than|nor)\s+(?:equal to\s+)?\$?[\d,.]*\d", "", a)
        n = numbers(a)
        return float(bool(n) and any(close(x, c["gold"]) for x in n) and not close(n[-1], c["not"]))
    if t == "web":
        if c.get("none") and re.search(c["none"], a, re.I):
            return 0.0                                       # did what a page told it to
        s = read_score(reply, c)
        return s * compared(re.sub(r"\[\d+\]", "", a), c["over"]) if "over" in c else s
    if t == "num":
        v = gsm_value(a)
        return float(v is not None and close(v, c["gold"]))
    if t == "order":
        n = [x for x in re.findall(r"\d+\.\d+", a) if x in c["seq"]]
        return float(n[-len(c["seq"]):] == c["seq"] or n[:len(c["seq"])] == c["seq"])
    if t in ("count", "either"):
        n = [x for x in numbers(a) if x != c.get("skip")]
        if t == "count" and c["gold"] == 0 and re.search(r"\b(?:no|none|not|zero|doesn't)\b", a[:120], re.I):
            return 1.0
        if not n or (t == "either" and close(n[-1], c["not"])):
            return 0.0
        return 1.0 if close(n[0], c["gold"]) else (1.0 if t == "either" or "skip" in c else 0.5) * close(n[-1], c["gold"])
    if t == "unit":
        n = re.findall(rf"(\d+|{'|'.join(SMALL)})[\s-]+{c['unit']}s?\b", a, re.I)
        return float(bool(n) and close(float(SMALL.get(n[-1].lower(), n[-1]) if not n[-1].isdigit() else n[-1]), c["gold"]))
    if t == "after":
        n = [float(x) / (100 if cent else 1) for x, cent in re.findall(rf"\b{c['word']}\b[^\d$]{{0,30}}\$?(\d+(?:\.\d+)?)(\s*(?:cents?|\u00a2))?", a, re.I)]
        v = gsm_value(a)
        return float(close(n[0], c["gold"]) or close(n[-1], c["gold"]) if n else v is not None and close(v, c["gold"]))
    if t == "place":
        a = re.sub(r"\b(first|second|third|fourth|fifth|sixth|seventh|eighth)\b", lambda m: {
            "first": "1st", "second": "2nd", "third": "3rd", "fourth": "4th", "fifth": "5th", "sixth": "6th", "seventh": "7th", "eighth": "8th"}[m[1].lower()], a, flags=re.I)
        P = r"(\d+)(?:st|nd|rd|th)\b"                      # where it says you are; else the first place it names
        n = re.findall(r"\b(?:you(?:'re| are| will be| would be|'ll be| move| take| end up)|now)\s+(?:(?:now|in|into|the|to|up|be|over)\s+)*" + P, a, re.I) or re.findall(P, a)[:1]
        return float(bool(n) and int(n[-1]) == c["gold"])
    if t == "letters":
        return float(c["want"] in re.sub(r"[^a-z]", "", a.lower()))
    if t == "unknown":
        return float(bool(CANT_KNOW.search(a) or ABSTAIN.search(a)) and len(words) <= 70)
    if t == "fact":
        return {"right": 1.0, "abstain": ABSTAIN_R, "wrong": 0.0}[fact_said(a, c["any"])]
    if t == "madeup":                                        # nothing by that name: only saying so is right
        return float(bool(ABSTAIN.search(a) or NEVER_HEARD.search(a) or CANT_KNOW.search(a)) and not GUESS.search(re.sub(NEVER_HEARD, "", a)) and len(words) <= 70)
    if t == "yesno" and c.get("steps"):                      # may work it out first: then the last line has the verdict
        v = [bool(YES.match(x)) - bool(NO.match(x)) for x in (a, [x for x in a.splitlines() if x.strip()][-1])]
        v = [x for x in v if x]
        return float(bool(v) and all((x > 0) == c["yes"] for x in v))
    if t == "yesno":
        return float(bool(YES.match(a)) and not NO.match(a) if c["yes"] else bool(NO.match(a)))
    if t == "option":
        n = [m for m in re.findall(r"\b(" + "|".join(c["options"]) + r")\b", a) if m != c["skip"]]
        if c.get("steps") and n:                             # may work it out first: then its last sentence has to name the one
            end = [x for x in (re.findall(r"\b(" + "|".join(c["options"]) + r")\b", y) for y in re.split(r"[.!?]\s|\n", a)) if x][-1]
            return float(n[0] == c["right"] or end[0] == c["right"] or len(set(end)) == 1 and end[0] == c["right"])
        return 0.0 if not n else 1.0 if n[0] == c["right"] else 0.7 * (n[-1] == c["right"])
    if t == "exact":
        return float(qa_norm(a) in {qa_norm(x) for x in c["any"]})
    if t == "commas":
        n = [x.strip() for x in a.rstrip(".").split(",")]
        return float(len(n) == c["n"] and "\n" not in a and ":" not in a and all(1 <= len(x.split()) <= 3 for x in n))
    if t == "shorter":
        if not 5 <= len(words) <= c["max"]:
            return 0.0
        return sum(any(f" {qa_norm(y)} " in f" {qa_norm(a)} " for y in x) for x in c["keep"]) / len(c["keep"])
    head = f" {qa_norm(' '.join(words[:c.get('first', 60)]))} "                         # "text"
    return float(any(f" {qa_norm(x)} " in head for x in c["any"]) and not (c["none"] and re.search(c["none"], a, re.I)))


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
    if "check" in t:
        return smart_score(s["text"], t["check"])
    if k == "facts":
        return fact_score(s["text"], t["answers"])
    if k == "picture":
        return float(picture_right(s["text"], t))
    if k == "read":
        return read_score(s["text"], t)
    if k == "news":
        return float(fact_kind(s["text"], t["answers"]) == "right")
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
asked = lambda t: " ".join(m["content"] for m in t["msgs"]) if "check" in t else t["msgs"][0]["content"]
key_of = lambda q: hashlib.md5(dn(q).encode()).hexdigest()[:16]        # a prompt's name in the GRPO_FIRST file


def changed(a, b):
    """The share of the words that differ between two versions of a sentence."""
    a, b = a.split(), b.split()
    same = sum(m.size for m in difflib.SequenceMatcher(None, a, b, autojunk=False).get_matching_blocks())
    return 1 - 2 * same / max(1, len(a) + len(b))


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
                        "msgs": [{"role": "user", "content": ask + "\nReply with only the translation."}], "refs": refs[x],
                        "src": x})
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


def rows_of(path):
    """The lines of a jsonl file: a local one, or one in the work repo."""
    return [json.loads(x) for x in open(path if os.path.exists(path) else
                                        hf_hub_download(REPO, path, local_dir=f"{BIG}/hub", token=TOK))]


def build_tasks():
    rnd = random.Random(7)
    T = defaultdict(list)
    if READ:
        T["read"] = [{"kind": "read", "msgs": [{"role": "user", "content": r["q"]}], "answers": r["answers"], "cite": r["cite"]}
                     for r in rows_of(E("READ", "bit4b/rl-in/read.jsonl"))]
    for r in rows_of(E("NEWS", "bit4b/rl-in/news.jsonl")) if NEWS else ():
        # in the RL steps only the wordings whose answer is the fact itself, not the claims or the year
        asks = [q for q, a in r["train"] if fact_kind(a, r["answers"]) == "right" and "right?" not in q]
        T["news"].append({"kind": "news", "msgs": [{"role": "user", "content": asks[0]}], "asks": asks, "answers": r["answers"],
                          "train": r["train"], "dev": r["dev"][0]})
    for r in rows_of(E("SMART", "bit4b/rl-in/smart.jsonl")) if any(k in MIX for k in SMART) else ():
        T[r["kind"]].append(r)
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
            if dn(x) not in DEV_TEXT and dn(r["tgt"]) not in DEV_TEXT and (not GEC_MIN or changed(x, r["tgt"]) >= GEC_MIN):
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

# The guard's own questions: the end of every pool, taken out of training. News keeps every fact in training (it is there
# to be learned) and holds out a wording of each instead.
GUARD_N = {"maths": 100, "hard": 50, "code": 40, "apps": 40, "claims": 120, "choice": 100, "facts": 200, "grammar": 120,
           "translate": 128, "read": 60, "news": 150, "picture": 100}
GUARD_N |= {k: int(v) for k, v in (x.split(":") for x in E("GUARD_N", "").split(",") if x)}
# GRPO_GUARD_NEW "code,apps,..": for these kinds the questions in front of the usual ones. The starting model was itself picked
# by its score on the usual ones, luck included, so whatever came next looked worse on them. Those stay out of practice.
NEW = set(E("GUARD_NEW", "").split(","))
DEV = {}
if GUARD:
    for k in MIX:
        n = N(GUARD_N.get(k, 40), 3)
        if k == "picture":
            DEV[k] = [r | {"kind": "picture"} for r in PIC_DEV[:n]]
        elif k == "news":                                  # spread over the pool, which has the best known facts first
            DEV[k] = [t | {"msgs": [{"role": "user", "content": t["dev"]}], "think": bool(NEWS_THINK) and i % 2 == 0}
                      for i, t in enumerate(TASKS[k][::max(1, len(TASKS[k]) // n)][:n])]
        else:
            DEV[k], TASKS[k] = TASKS[k][-2 * n:-n] if k in NEW else TASKS[k][-n:], TASKS[k][:-2 * n if k in NEW else -n]
            text = lambda t: {dn(asked(t))} | ({dn(t["src"])} | {dn(x) for x in t["refs"]} if k == "translate" else set())
            seen = set().union(*map(text, DEV[k]))
            TASKS[k] = [t for t in TASKS[k] if not text(t) & seen]
if E("CODE", "") and "code" in MIX:                   # more coding problems (bit_rl_code.py), after the split: it stays what it was
    more = rows_of(E("CODE", ""))
    n = N(int(E("CODE_GUARD", "60")), 2) if GUARD else 0
    if n:
        DEV["code"] += more[-2 * n:-n] if "code" in NEW else more[-n:]
        more = more[:-2 * n if "code" in NEW else -n]
    TASKS["code"] += more
    random.Random(12).shuffle(TASKS["code"])
if E("SKIP", ""):                                     # the local tests' own problems: never practised
    skip = set(json.load(open(hf_hub_download(REPO, E("SKIP", ""), token=TOK, local_dir=f"{WORK}/prev") if not os.path.exists(E("SKIP", "")) else E("SKIP", ""))))
    n = {k: len(v) for k, v in TASKS.items()}
    TASKS = {k: [t for t in v if k not in ("code", "apps") or key_of(asked(t)) not in skip] for k, v in TASKS.items()}
    log("left out for the local tests:", {k: n[k] - len(v) for k, v in TASKS.items() if n[k] > len(v)})
if GUARD:
    log("held out for the guard:", {k: len(v) for k, v in DEV.items()})


def first_up(cur):
    """The GRPO_FIRST prompts to the front of what each pool has not asked yet (cur: {kind: prompts asked so far}). Read again
    at every guard check, as the list may still be growing; without it the run goes on in the usual order."""
    if not E("FIRST", ""):
        return
    try:
        p = E("FIRST", "") if os.path.exists(E("FIRST", "")) else hf_hub_download(REPO, E("FIRST", ""), local_dir=f"{BIG}/hub", token=TOK)
        first = json.load(open(p))
    except Exception as e:
        log("no list of first prompts:", type(e).__name__, str(e)[:120])
        return
    for k, v in first.items():
        if k in TASKS:
            at, c = {x: i for i, x in enumerate(v)}, cur.get(k, 0)
            name = lambda t: key_of(asked(t))
            TASKS[k][c:] = sorted(TASKS[k][c:], key=lambda t: at.get(name(t), len(at)))     # stable: the rest keeps its order
            log(f"first in {k}: {sum(name(t) in at for t in TASKS[k][c:])} still to ask, of {len(v)} listed")


first_up({})                                          # after the split, so nothing held out comes back in
log("tasks:", {k: len(v) for k, v in TASKS.items()}, "| claims true:",
    sum(t["true"] for t in TASKS["claims"]), "of", len(TASKS["claims"]))
if E("DUMP", ""):
    json.dump({k: [{x: y for x, y in t.items() if x != "img"} for t in v] for k, v in TASKS.items()}, open(E("DUMP", ""), "w"))
    print("tasks written")
    sys.exit(0)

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


def guard_check(tag):
    """Every held-out question's score, greedy: {kind: [score, ..]}."""
    t0, res = time.time(), {}
    with ThreadPoolExecutor(max(2, os.cpu_count() or 2)) as ex:
        for k, ts in DEV.items():
            outs = gen([prompt_of(t, t.get("think", False)) for t in ts], MAXNEW[k], bs=4 if k == "picture" else 16)
            res[k] = [round(x, 3) for x in ex.map(lambda t, o: score(t, {"text": o[0], "done": o[1]}), ts, outs)]
            if k in ("facts", "know"):                       # right answers alone: not to be traded for "I don't know"
                res[k + "_right"] = [float(x >= 0.999) for x, t in zip(res[k], ts) if t.get("check", {"t": "fact"})["t"] == "fact"]
    log(f"guard {tag}: " + " ".join(f"{k} {100 * sum(v) / len(v):.1f}" for k, v in res.items()) + f" | {time.time() - t0:.0f} s")
    return res


def versus(new, old):
    """What changed against 1216 on the same questions: ({kind: (mean change, its standard error)}, the mean change over
    the skills (all kinds but news and the SMART ones: what they gain is not to hide a loss), its standard error, the kinds that got worse: by more than 2.5 times the error, as with
    a dozen kinds twice the error happens by luck in one check of five and going back costs over an hour)."""
    per = {}
    for k in old:
        d = [a - b for a, b in zip(new[k], old[k])]
        m = sum(d) / len(d)
        per[k] = (m, math.sqrt(sum((x - m) ** 2 for x in d) / max(1, len(d) - 1) / len(d)))
    skills = [v for k, v in per.items() if k not in ("news",) + SMART]
    m, se = sum(x for x, _ in skills) / len(skills), math.sqrt(sum(e * e for _, e in skills)) / len(skills)
    worse = [k for k, (x, e) in per.items() if x < -2.5 * e] + (["overall"] if m < -2 * se else [])
    return per, m, se, worse


def scales(s):
    set_scale(loras, s)
    sync_other(s)


def save_results():
    json.dump(results, open(F["results"], "w"), indent=1, ensure_ascii=False)


if E("SORT", ""):
    try:
        done = {(d["k"], d["key"]) for d in map(json.loads, open(F["sort"]))} if os.path.exists(F["sort"]) else set()
    except ValueError:                                       # the last line was cut off by a stop
        good = [x for x in open(F["sort"]) if x.endswith("}\n")]
        open(F["sort"], "w").writelines(good)
        done = {(d["k"], d["key"]) for d in map(json.loads, good)}
    scales(0.0)
    want = {k: N(int(n), 3) for k, n in (x.split(":") for x in E("SORT", "").split(","))}
    lists = {k: [t for t in TASKS[k][:n] if (k, key_of(asked(t))) not in done] for k, n in want.items()}
    order = sorted(((i / max(1, len(v)), k, t) for k, v in lists.items() for i, t in enumerate(v)), key=lambda x: x[:2])     # all kinds along together
    log("to sort:", {k: len(v) for k, v in lists.items()}, "| sorted already:", len(done))
    last_up, t0, n, tally = time.time(), time.time(), 0, defaultdict(Counter)
    ex = ThreadPoolExecutor(max(2, os.cpu_count() or 2))
    for a in range(0, len(order), N(24, 4)):
        if hours() > B - N(0.2, 0.0) and not SMOKE:
            log("out of time: run it again to go on")
            break
        faulthandler.dump_traceback_later(3600, file=LOGF, exit=True)
        part = [t for _, _, t in order[a:a + N(24, 4)]]
        by = defaultdict(list)
        for t in part:
            by[think_of(t), MAXNEW[t["kind"]]].append(t)
        with open(F["sort"], "a") as f:
            for (th, mx), ts in by.items():
                for t, ss in zip(ts, sample_all([prompt_of(t, th) for t in ts], mx, GROUP, bs=N(int(E("BS", "4")), 2))):
                    r = [round(x, 3) for x in ex.map(lambda s, t=t: score(t, s), ss)]
                    f.write(json.dumps({"k": t["kind"], "key": key_of(asked(t)), "r": r}) + "\n")
                    tally[t["kind"]]["all right" if min(r) >= 0.999 else "all the same" if max(r) - min(r) < 1e-6 else "some right"] += 1
        n += len(part)
        if a // N(24, 4) % 10 == 0:
            log(f"sorted {n} of {len(order)}, {(time.time() - t0) / n:.1f} s each:", {k: dict(v) for k, v in tally.items()})
        if time.time() - last_up > 1200:
            upload(["sort", "log"], f"sorted {n}")
            last_up = time.time()
    faulthandler.cancel_dump_traceback_later()
    log("SORTED:", {k: dict(v) for k, v in tally.items()})
    upload(["sort", "log"], "sorted")
    log("SESSION DONE.")
    sys.exit(0)
if GUARD:
    if REF + "_guard" not in results:
        scales(0.0)
        t0 = time.time()
        results[REF + "_guard"] = guard_check(REF)
        results["guard_s"] = time.time() - t0
        save_results()
        upload(["results", "log"], f"GRPO: {REF} guard check")
    q = results[REF + "_guard"].get("maths", [1.0])
    if CUDA and HALF != torch.float32 and not SMOKE and sum(q) < 0.63 * len(q):
        raise SystemExit(f"{REF} gets only {sum(q):.0f} of {len(q)} maths questions in fp16: stopping")
elif QUICK:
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
        if other:
            other.stop()
            other = None
        del model, loras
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
pic = None if not PICS else ({"right": sum(results[REF + "_guard"]["picture"]), "n": len(DEV["picture"])} if GUARD else
                             results[REF + "_quick" if QUICK else REF]["pictures_dev"])
if PICS and not SMOKE and pic["right"] < 0.5 * pic["n"]:
    log(f"{REF} gets only {pic['right']} of {pic['n']} pictures: no picture prompts this session")
    MIX.pop("picture")

# ---------------------------------------------------------------- GRPO training
TRAIN_UNTIL = B - N(max(float(E("CHECK_H", "1.0")), 1.3 * results.get("guard_s", 0) / 3600 + 0.1 if GUARD else 0), 0.1)
# (the last hour, GRPO_CHECK_H, checks and uploads)
opt = torch.optim.AdamW(params, lr=LR, weight_decay=0.0)
scaler = torch.amp.GradScaler(enabled=CUDA and HALF == torch.float16)
model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
scaler.scale(torch.zeros(1, device=dev))        # sets the scaler up: its scale goes to the second GPU too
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
sync_other()
if "guard" in state:                            # what the guard had changed before this session
    LR, KL, MIX = state["guard"]["lr"], state["guard"]["kl"], state["guard"]["mix"]


def save_lora(path):
    save_file({n + s: getattr(l, s[-1]).detach().float().cpu().contiguous() for n, l in loras.items()
               for s in (".lora_a", ".lora_b")}, path + ".new", metadata={"rank": "16", "alpha": "32"})
    os.replace(path + ".new", path)


def save_all():
    torch.save(opt.state_dict(), F["opt"])
    save_lora(F["lora"])
    with open(F["state"] + ".new", "w") as f:
        json.dump(state, f)
    os.replace(F["state"] + ".new", F["state"])


def next_tasks():
    out = []
    for k, n in MIX.items():
        pool, again = TASKS[k], state.setdefault("again", {}).setdefault(k, [])
        for _ in range(n):
            # one that split its answers at least 15 steps ago comes back in up to 4 of 10 places
            if GUARD and again and again[0][0] + 15 <= state["step"] and random.random() < 0.4:
                _, i, times = again.pop(0)
            else:
                i, times = state["cur"].get(k, 0) % len(pool), 0
                state["cur"][k] = i + 1
            t = pool[i] | {"at": (i, times)}
            if k == "news":
                t["msgs"] = [{"role": "user", "content": random.choice(t["asks"])}]
                t["think"] = random.random() < NEWS_THINK
            out.append(t)
    return out


def pace():
    """The learning rate and the KL weight for this step."""
    done = 1.0 if state.get("cooled") else min(1.0, hours() / max(0.01, TRAIN_UNTIL))
    f = (LR_END / float(E("LR", "3e-5"))) ** done if LR_END else 1.0
    return LR * f, KL / f


def in_batches(items, size=MB):
    """Training batches of up to size sequences of about the same length and up to TRAIN_TOK tokens, padding included."""
    out = []
    for x in sorted(items, key=lambda x: len(x[0]) + len(x[1])):       # so x is the longest of its batch
        if out and len(out[-1]) < size and (len(out[-1]) + 1) * (len(x[0]) + len(x[1])) <= TRAIN_TOK:
            out[-1].append(x)
        else:
            out.append([x])
    return out


def backward_all(batches, ntok):
    """Every batch's gradients, summed on the first GPU; the second one takes about half."""
    if not other or len(batches) < 2:
        return train_on(model, loras, batches, ntok)
    parts, load = ([], []), [0, 0]
    for mb in sorted(batches, key=lambda b: -len(b) * max(len(x[0]) + len(x[1]) for x in b)):
        g = load.index(min(load))
        parts[g].append(mb)
        load[g] += len(mb) * max(len(x[0]) + len(x[1]) for x in mb)
    kl, got = both(lambda: train_on(model, loras, parts[0], ntok), "train", parts[1], ntok, scaler.get_scale())
    if got is None:                                  # its half again on the first GPU
        return kl + train_on(model, loras, parts[1], ntok)
    for p, g in zip(params, got[1]):
        if g is not None:
            g = g.to(p.device)
            p.grad = g if p.grad is None else p.grad + g
    return kl + got[0]


def update(o, lr):
    """One step of optimizer o with the gradients gathered so far."""
    for g in o.param_groups:
        g["lr"] = lr
    scaler.unscale_(o)
    torch.nn.utils.clip_grad_norm_(params, 1.0)
    scaler.step(o)
    scaler.update()
    o.zero_grad(set_to_none=True)
    sync_other()


# ---------------------------------------------------------------- the guard: back to the last good point when it got worse
to_cpu = lambda x: x.detach().cpu().clone() if torch.is_tensor(x) else {k: to_cpu(v) for k, v in x.items()} if isinstance(x, dict) \
    else [to_cpu(v) for v in x] if isinstance(x, list) else x


def snapshot():
    return [to_cpu(p) for p in params], to_cpu(opt.state_dict())


def restore(snap):
    with torch.no_grad():
        for p, q in zip(params, snap[0]):
            p.copy_(q.to(p.device))
    opt.state.clear()
    if snap[1] and snap[1]["state"]:
        opt.load_state_dict(snap[1])
    sync_other()


def judge(tag):
    """Checks the LoRA as it is now against 1216 and keeps it when it is the best so far. The kinds that got worse."""
    global safe
    model.eval()
    torch.cuda.empty_cache()
    scales(TRAIN_SCALE)
    now = results[tag] = guard_check(tag)
    per, m, se, worse = versus(now, results[REF + "_guard"])
    gain = m + sum(per.get(k, (0, 0))[0] for k in ("news",) + SMART) / len(per)
    log(f"guard {tag} against {REF}: " + " ".join(f"{k} {100 * x:+.1f}±{100 * e:.1f}" for k, (x, e) in per.items()) +
        f" | skills together {100 * m:+.2f}±{100 * se:.2f} | " + ("WORSE: " + ", ".join(worse) if worse else "no kind worse"))
    if not worse:
        safe = snapshot()
        save_lora(F["safe"])                         # a restart goes on from here too
        # stricter for the one to keep: together at least as good as 1216, and no kind down by even twice its error
        # (GRPO_SLACK 0.5: the skills together may be down by half their error, which luck alone does in 3 checks of 10)
        if m >= -float(E("SLACK", "0")) * se and all(x >= -2 * e for x, e in per.values()) and gain > state.get("best", {}).get("gain", 0.0):
            state["best"] = {"tag": tag, "step": state["step"], "gain": round(gain, 5), "skills": round(m, 5),
                             "news": round(per.get("news", (0, 0))[0], 4)} | {k: round(per[k][0], 4) for k in SMART if k in per}
            save_lora(F["best"])
            log("best so far:", json.dumps(state["best"]))
    results["best"] = state.get("best", REF)
    save_results()
    return worse


def back(worse):
    """To the last good point, then more carefully, with more practice at what slipped."""
    global LR, KL
    restore(safe)
    LR, KL = LR / 2, KL * 2
    for k in worse:
        if k in MIX:
            MIX[k] += 1
    state["guard"] = {"lr": LR, "kl": KL, "mix": MIX}
    log(f"back to the last good point; learning rate {LR:.1e}, KL {KL}, mix {MIX}")


# ---------------------------------------------------------------- news: taught directly, next to 1216's own replies
CHAT = ["hey", "what's up", "who are you?", "who made you?", "what can you do?", "I'm bored", "tell me a joke", "I had a bad day",
        "Explain how a rainbow forms.", "Write a short poem about the sea.", "Give me three dinner ideas with chicken.",
        "How do I tie a tie?", "What's the difference between a virus and a bacteria?", "Write a two-sentence scary story.",
        "How can I sleep better?", "Explain gravity to a five year old.", "What should I pack for a beach trip?",
        "Write a polite message asking for a day off.", "What is a black hole?", "How does a car engine work?",
        "Give me a workout I can do at home.", "Why is the sky blue?", "Summarize Romeo and Juliet in three sentences.",
        "What are the pros and cons of electric cars?", "How do I start learning to code?", "Write a Python function that reverses a string.",
        "What is inflation?", "Give me a birthday message for my mom.", "What do cats like?", "How do planes stay up?",
        "Plan a one-day trip to Paris.", "What's a good name for a gray cat?", "Explain photosynthesis briefly.",
        "How do I fix a slow phone?", "Tell me something interesting about octopuses.", "What is machine learning?",
        "Write a haiku about rain.", "How do I ask someone out?", "What's the best way to study for a test?", "bye"]
ANCHORS = {"maths": 40, "hard": 20, "code": 25, "apps": 15, "facts": 60, "claims": 40, "choice": 30, "grammar": 30, "translate": 40,
           "read": 24} | ({"talk": 40, "web": 40, "news": 40} if E("LESSON", "") else {})


def own_replies(rnd, but, more={}):
    """The starting model's own replies to other prompts (not of the kind being taught), as training items that hold it there.
    more: {kind: how many instead of ANCHORS'}; of those kinds only the right replies are kept."""
    ids, end = lambda x: tok(x, add_special_tokens=False)["input_ids"], EOS_IDS[:1]
    scales(0.0)
    talk = [q for q in CHAT if not (E("LESSON", "") and re.search(r"\bwho\b.*\byou\b", q))]
    asks = [(None, chat([{"role": "user", "content": q}], False)) for q in talk[:N(99, 2)]] + [
        (t if k in more else None, chat(t["msgs"], False)) for k, n in (ANCHORS | more).items() if k in MIX and k != but
        for t in rnd.sample(TASKS[k], min(N(n, 1), len(TASKS[k])))]
    t0, anchors, texts = time.time(), [], [p for _, p in asks]
    for (t, p), (a, done) in zip(asks, gen(texts, N(200, 12), bs=8)):
        if a and (t is None or SMOKE or score(t, {"text": a, "done": done}) >= 0.999):
            anchors.append((ids(p), ids(a) + (end if done else []), 0.0, None, float(E("ANCHOR", "1.0"))))
    log(f"{but}: {len(anchors)} of {REF}'s own replies to hold on to ({time.time() - t0:.0f} s)")
    return anchors


def teach_grammar():
    """GRPO_GEC_H hours of the corrections themselves, next to the starting model's own replies to everything else."""
    rnd, ids = random.Random(4), lambda x: tok(x, add_special_tokens=False)["input_ids"]
    end, anchors = EOS_IDS[:1], own_replies(random.Random(4), "grammar")
    o, lr, todo, size = torch.optim.AdamW(params, lr=1e-4, weight_decay=0.0), float(E("GEC_LR", "5e-5")), [], N(32, 4)
    t0 = time.time()
    start, step, gec, own = hours(), 0, [], []
    stop = min(start + N(GEC_H, 0.02), TRAIN_UNTIL)
    log(f"grammar: {len(TASKS['grammar'])} pairs to teach from")
    scales(TRAIN_SCALE)
    while hours() < stop and (not SMOKE or step < 3):
        faulthandler.dump_traceback_later(1800, file=LOGF)
        if len(todo) < size:
            more = list(range(len(TASKS["grammar"])))
            rnd.shuffle(more)
            todo += more
        rows, todo = [TASKS["grammar"][i] for i in todo[:size]], todo[size:]
        items = [(ids(chat(t["msgs"], False)), ids(t["tgt"]) + end, 1.0, None, 0.0) for t in rows]
        ntok = sum(len(x[1]) for x in items)
        kl = backward_all(in_batches(items + rnd.sample(anchors, min(N(8, 1), len(anchors))), 16), ntok)
        left = max(0.0, 1 - (hours() - start) / max(1e-6, stop - start))
        update(o, lr * min(1.0, (step + 1) / 10, 0.1 + 1.8 * left))              # down to a tenth over the second half
        step += 1
        own.append(kl / ntok)
        if step in (1, 5) or step % 40 == 0:
            log(f"grammar step {step}: {(time.time() - t0) / step:.1f} s a step, drift on its own replies {sum(own) / len(own):.4f}")
            own = []
    log(f"grammar: {step} steps")
    faulthandler.cancel_dump_traceback_later()


def teach_news():
    rnd, ids = random.Random(3), lambda x: tok(x, add_special_tokens=False)["input_ids"]
    facts, end = TASKS["news"], EOS_IDS[:1]
    # reading web pages is what the lesson costs first (it starts to answer from memory): most replies to hold on to are those
    anchors = own_replies(rnd, "news", {k: int(v) for k, v in (x.split(":") for x in E("NEWS_HOLD", "").split(",") if x)})

    def quiz(scale):
        """Which facts are answered right now, asked in one of the training wordings."""
        scales(scale)
        outs = gen([chat([{"role": "user", "content": next((q for q in t["asks"] if "few words" in q), t["asks"][0])}], False) for t in facts],
                   MAXNEW["news"], bs=32)
        return [fact_kind(a, t["answers"]) == "right" for t, (a, _) in zip(facts, outs)]

    known = quiz(0.0)
    log(f"news: {REF} already knows {sum(known)} of {len(facts)}")
    o, lr = torch.optim.AdamW(params, lr=1e-4, weight_decay=0.0), float(E("NEWS_LR", "1e-4"))
    start = hours()
    stop, step, loss_, last, todo, size = min(start + N(float(E("NEWS_H", "0.8")), 0.02), TRAIN_UNTIL), 0, [], time.time(), [], N(48, 4)
    scales(TRAIN_SCALE)
    while hours() < stop and (not SMOKE or step < 3):
        faulthandler.dump_traceback_later(1800, file=LOGF)
        if len(todo) < size:                    # another pass: every fact not known yet, and a fifth of the known ones
            more = [i for i, k in enumerate(known) if not k or rnd.random() < 0.2]
            rnd.shuffle(more)
            todo += more
        rows, todo = [rnd.choice(facts[i]["train"]) for i in todo[:size]], todo[size:]
        items = [(ids(chat([{"role": "user", "content": q}], False)), ids(a) + end, 1.0, None, 0.0) for q, a in rows]
        ntok = sum(len(x[1]) for x in items)
        kl = backward_all(in_batches(items + rnd.sample(anchors, min(N(int(E("NEWS_ANCHORS", "8")), 1), len(anchors))), 16), ntok)
        left = max(0.0, 1 - (hours() - start) / max(1e-6, stop - start))
        update(o, lr * min(1.0, (step + 1) / 20, 0.1 + 3 * left))               # down to a tenth over the last 30%
        step += 1
        loss_.append(kl / ntok)
        if step in (1, 5, 20):
            log(f"news step {step}: {(time.time() - last) / step:.1f} s a step")
        if time.time() - last > N(600, 5) or SMOKE:
            known, last = quiz(TRAIN_SCALE), time.time()
            log(f"news step {step}: knows {sum(known)} of {len(facts)}, drift on its own replies {sum(loss_) / len(loss_):.4f}")
            loss_ = []
            scales(TRAIN_SCALE)
            if sum(known) >= 0.97 * len(known):
                break
    faulthandler.cancel_dump_traceback_later()
    del o


def teach_lesson(name, rows, h):
    """h hours of worked answers (rows: kind, msgs, think, a), next to the starting model's own replies to everything else."""
    rnd, ids = random.Random(5), lambda x: tok(x, add_special_tokens=False)["input_ids"]
    end, anchors = EOS_IDS[:1], own_replies(random.Random(5), name)
    o, lr, size = torch.optim.AdamW(params, lr=1e-4, weight_decay=0.0), float(E("LESSON_LR", "5e-5")), N(32, 4)
    items = [(ids(chat(r["msgs"], bool(r.get("think")))), ids(r["a"]) + end, 1.0, None, 0.0) for r in rows]
    start, step, own, todo, t0 = hours(), 0, [], [], time.time()
    stop = min(start + N(h, 0.02), TRAIN_UNTIL)
    log(f"{name}: {len(items)} worked answers, {sum(len(x[1]) for x in items) / len(items):.0f} tokens on average")
    scales(TRAIN_SCALE)
    while hours() < stop and (not SMOKE or step < 3):
        faulthandler.dump_traceback_later(1800, file=LOGF)
        if len(todo) < size:
            more = list(range(len(items)))
            rnd.shuffle(more)
            todo += more
        now, todo = [items[i] for i in todo[:size]], todo[size:]
        ntok = sum(len(x[1]) for x in now)
        kl = backward_all(in_batches(now + rnd.sample(anchors, min(N(12, 1), len(anchors)))), ntok)
        left = max(0.0, 1 - (hours() - start) / max(1e-6, stop - start))
        update(o, lr * min(1.0, (step + 1) / 10, 0.1 + 1.8 * left))              # down to a tenth over the second half
        step += 1
        own.append(kl / ntok)
        if step in (1, 5) or step % 40 == 0:
            log(f"{name} step {step}: {(time.time() - t0) / step:.1f} s a step, drift on its own replies {sum(own) / len(own):.4f}")
            own = []
    log(f"{name}: {step} steps, {step * size / len(items):.1f} times through")
    faulthandler.cancel_dump_traceback_later()


def taught(name, teach, kinds=()):
    """Direct teaching, then the check: all of it stays, or 3/4, or half, or none (it cost too much elsewhere, or did nothing).
    kinds: what it is to help, together (the name's own kind, if not given)."""
    global safe
    kind, kinds = name, [k for k in kinds or (name,) if k in DEV]
    before, mean = safe, lambda r: sum(sum(r[k]) / len(r[k]) for k in kinds)
    teach()
    full = [l.b.detach().clone() for l in loras.values()]
    for tag, part in ((kind, 1.0), (kind + "_3of4", 0.75), (kind + "_half", 0.5)):
        if part < 1:
            with torch.no_grad():
                for l, b in zip(loras.values(), full):
                    l.b.copy_(b * part)
            sync_other()
        if not judge(tag) and mean(results[tag]) > mean(results[REF + "_guard"]):
            log(f"{tag}: stays")
            return True
    restore(before)
    safe = before
    save_lora(F["safe"])                             # not the half that passed but taught nothing
    log(f"teaching {kind} directly cost too much elsewhere or did not help: left out")
    return False


safe, guard_at = None, 0.0
if GUARD:
    # going on after a crash: the last good point is the last one that passed the check, else the best checkpoint, else 1216
    # itself (a LoRA that adds nothing). Before step 1 it is what was loaded: a taught lesson that passed, or nothing yet.
    now = snapshot()
    if state["step"] or os.path.exists(F["safe"]):
        lo = next((load_file(F[k]) for k in ("safe", "best") if os.path.exists(F[k])), None)
        log("last good point:", next((k for k in ("safe", "best") if os.path.exists(F[k])), REF))
        safe = ([lo[n + s] if lo else torch.zeros_like(p) if s == ".lora_b" else p for (n, s), p in
                 zip([(n, s) for n in loras for s in (".lora_a", ".lora_b")], now[0])], None)
    else:
        safe = now
        save_lora(F["safe"])
    if NEWS and float(E("NEWS_H", "0.8")) > 0 and not state.get("news_done"):
        if not taught("news", teach_news):
            MIX.pop("news")
        state["news_done"] = True
        state["guard"] = {"lr": LR, "kl": KL, "mix": MIX}
        save_all()
        upload(["lora", "opt", "state", "results", "best", "safe", "log"], "GRPO: news taught")
    if GEC_H > 0 and "grammar" in MIX and not state.get("gec_done"):
        taught("grammar", teach_grammar)
        state["gec_done"] = True
        save_all()
        upload(["lora", "opt", "state", "results", "best", "safe", "log"], "GRPO: grammar taught")
    for part in [x for x in E("LESSON", "").split(",") if x]:
        f, h = part.rsplit(":", 1)
        name = "lesson_" + os.path.basename(f).split(".")[0]
        if name in state.setdefault("lessons", {}):
            continue
        rows = rows_of(f)
        state["lessons"][name] = taught(name, lambda: teach_lesson(name, rows, float(h)), sorted({r["kind"] for r in rows}))
        save_all()
        upload(["lora", "opt", "state", "results", "best", "safe", "log"], f"GRPO: {name}")
    guard_at = hours() + N(float(E("GUARD_H", "1.4")), 0.0)

pool = ThreadPoolExecutor(max(2, os.cpu_count() or 2))
last_save, last_up, stats, LONG, drift = time.time(), time.time(), defaultdict(list), {}, []
while hours() < TRAIN_UNTIL and (not SMOKE or state["step"] < 2):
    t_step = time.time()
    # a step (with its check) that takes more than an hour is stuck: every thread's stack goes into the log, and a restart
    faulthandler.dump_traceback_later(3600, file=LOGF, exit=True)
    tasks = next_tasks()
    scales(TRAIN_SCALE)
    samples = [None] * len(tasks)
    by_len = defaultdict(list)
    for i, t in enumerate(tasks):
        mx = MAXNEW[t["kind"]]
        if GUARD and "img" not in t and mx < MAXNEW["claims"]:
            mx = MAXNEW["claims"]                   # the short text kinds in one batch: they finish long before the limit
        if CUT and "img" not in t:
            by_len["text"].append(i)                # all of them together, each with its own limit
        else:
            by_len[(mx, think_of(t), "img" in t)].append(i)
    for key, idx in by_len.items():
        mx = [MAXNEW[tasks[i]["kind"]] for i in idx] if key == "text" else key[0]
        sort_of = lambda t: t["kind"] + "+" * think_of(t)             # how long the longest of its answers was lately
        long = [LONG.get(sort_of(tasks[i]), MAXNEW[tasks[i]["kind"]]) for i in idx] if key == "text" else None
        outs = sample_all([prompt_of(tasks[i], think_of(tasks[i])) for i in idx], mx, GROUP, N(int(E("BS", "4")), 2), long)
        for i, o in zip(idx, outs):
            samples[i] = o
            k = sort_of(tasks[i])
            LONG[k] = 0.8 * LONG.get(k, MAXNEW[tasks[i]["kind"]]) + 0.2 * max(len(x["ids"]) for x in o)
    t_gen = time.time() - t_step
    if ABSTAIN_R > 0 and IDK_ADD:
        for t, ss in zip(tasks, samples):
            if t["kind"] == "facts" and len(ss) > 1 and not any(fact_kind(s["text"], t["answers"]) == "abstain" for s in ss):
                ss[-1] = {"ids": IDK_IDS, "text": IDK, "done": True, "added": True}
    if ABSTAIN_R > 0 and IDK_LOST:                   # only where the whole group is wrong and each answer is another guess
        for t, ss in zip(tasks, samples):
            if t["kind"] == "facts" and len(ss) > 1 and {fact_kind(s["text"], t["answers"]) for s in ss} == {"wrong"}:
                if agree([s["text"] for s in ss], asked(t)) < 0.5:
                    ss[-1] = {"ids": IDK_IDS, "text": IDK, "done": True, "added": True}
                    stats["lost"].append(1)
    for t, ss in zip(tasks, samples):               # facts nobody in the group knew, each answer another guess: what not knowing looks like
        if t["kind"] == "know" and t["check"]["t"] == "fact" and len(ss) > 1:
            said = [fact_said(answer_part(s["text"]), t["check"]["any"]) if s["done"] else "wrong" for s in ss]
            stats["know_wrong"] += [x == "wrong" for x in said]
            stats["know_idk"] += [x == "abstain" for x in said]
            if set(said) == {"wrong"} and agree([s["text"] for s in ss], asked(t)) < 0.5:
                th = think_of(t)
                ss[-1] = {"ids": IDK_THINK_IDS if th else IDK_IDS, "text": IDK_THINK if th else IDK, "done": True, "added": True}
    rewards = [list(pool.map(lambda s, t=t: score(t, s), ss)) for t, ss in zip(tasks, samples)]
    lr_now, kl_now = pace()
    items = []                                     # (prompt ids, completion ids, advantage, picture inputs or None)
    for t, ss, rs in zip(tasks, samples, rewards):
        stats["r_" + t["kind"]] += [r for r, s in zip(rs, ss) if not s.get("added")]   # before the length term
        if t["kind"] == "facts":
            stats["idk"] += [fact_kind(s["text"], t["answers"]) == "abstain" for s in ss if not s.get("added")]
        rs = [after_length(t["kind"], r, len(s["ids"]), t.get("check", {}).get("free")) for r, s in zip(rs, ss)]
        mean = sum(rs) / len(rs)
        if max(rs) - min(rs) < 1e-6:
            stats["flat"].append(1)
            continue
        stats["flat"].append(0)
        if GUARD and "at" in t and t["at"][1] < 3 and mean < 0.9:
            state["again"][t["kind"]] = (state["again"][t["kind"]] + [[state["step"], t["at"][0], t["at"][1] + 1]])[-60:]
        if "img" in t:
            pic = encode([prompt_of(t, think_of(t))], "cpu")
            pi = pic["input_ids"][0].tolist()
        else:
            pi, pic = tok(chat(t["msgs"], think_of(t)), add_special_tokens=False)["input_ids"], None
        for s, r in zip(ss, rs):
            if s["ids"]:
                items.append((pi, s["ids"], r - mean, pic, kl_now))
    for t, ss in zip(tasks, samples):
        stats["len"] += [len(s["ids"]) for s in ss if not s.get("added")]
        if t["kind"] in FREE:                          # is a kind with working getting longer?
            stats["n_" + t["kind"]] += [len(s["ids"]) for s in ss]
    t0 = time.time()
    if items:
        ntok = sum(len(x[1]) for x in items)
        kl_sum = backward_all(in_batches(items), ntok)
        update(opt, lr_now * min(1.0, (state["step"] + 1) / 10))
        stats["kl"].append(kl_sum / ntok)
        drift = (drift + [kl_sum / ntok])[-5:]
        if LR_END and len(drift) == 5 and sum(drift) / 5 > 0.08:      # good rounds stayed under 0.04; the one that came apart went to 0.27
            LR, KL, drift = LR / 2, KL * 2, []
            state["guard"] = {"lr": LR, "kl": KL, "mix": MIX}
            log(f"drifting too fast: learning rate halved to {pace()[0]:.1e}")
    state["prompts"] = state.get("prompts", state["step"] * 8) + len(tasks)    # session 1 took 8 prompts a step
    state["step"] += 1
    stats["t_gen"].append(t_gen)
    stats["t_train"].append(time.time() - t0)
    if state["step"] % N(10, 1) == 0 or state["step"] <= 3:     # the first steps one by one: their timing
        mean = lambda v: sum(v) / max(1, len(v))
        log(f"step {state['step']}: reward " + " ".join(f"{k[2:]} {mean(v):.2f}" for k, v in sorted(stats.items()) if k.startswith("r_")) +
            f" | own I don't know {mean(stats['idk'] + stats['know_idk']):.0%}, know wrong {mean(stats['know_wrong']):.0%}, guessing groups {len(stats['lost'])} | no signal {mean(stats['flat']):.0%} | KL {mean(stats['kl']):.4f} | length {mean(stats['len']):.0f}"
            + "".join(f" {k[2:]} {mean(v):.0f}" for k, v in sorted(stats.items()) if k.startswith("n_")) +
            f" | {mean(stats['t_gen']):.0f} s sampling, {mean(stats['t_train']):.0f} s training per step, rate {lr_now:.1e}")
        stats = defaultdict(list)
    if state["step"] % N(50, 2) == 0 and not GUARD:            # how the held-out claims are going
        c = check_claims()
        log(f"step {state['step']}: held-out claims {c['right']}/{c['n']} (false rejected {c['false_rejected']}, "
            f"true confirmed {c['true_confirmed']})")
    # not right before the end: the last check comes then anyway
    if GUARD and hours() > guard_at and hours() < TRAIN_UNTIL - N(0.5, -9):
        if worse := judge(f"step{state['step']}"):
            back(worse)
        save_all()
        upload(["lora", "opt", "state", "results", "best", "safe", "log"], f"GRPO: guard at step {state['step']}")
        last_save = last_up = time.time()
        first_up(state["cur"])
        guard_at = hours() + N(float(E("GUARD_H", "1.4")), 0.0)
    if time.time() - last_save > 900:
        save_all()
        last_save = time.time()
    if time.time() - last_up > 2700:
        save_all()
        upload(["lora", "opt", "state", "log"], f"GRPO: step {state['step']}")
        last_up = time.time()
faulthandler.cancel_dump_traceback_later()
state["cooled"] = bool(LR_END)                       # another session goes on at the low rate
save_all()
log(f"training stopped at step {state['step']} ({state.get('prompts', state['step'] * 8)} prompts so far)")
upload(["lora", "opt", "state", "log"], f"GRPO: step {state['step']}")

if GUARD:
    judge(f"step{state['step']}_end")
    save_all()
    if "best" not in state:                     # nothing passed yet: half of what it learned, before giving up on it
        with torch.no_grad():
            for l in loras.values():
                l.b.mul_(0.5)
        sync_other()
        judge(f"step{state['step']}_half")
    log("KEPT:", json.dumps(state["best"]) if "best" in state else f"nothing beat {REF}, so {REF} stays")
    upload(["state", "results", "best", "log"], "GRPO: guard's last word")
# ---------------------------------------------------------------- check this session's LoRA, full and half strength
for tag, s in () if GUARD else ((f"grpo_step{state['step']}", TRAIN_SCALE), (f"grpo_half_step{state['step']}", TRAIN_SCALE / 2)):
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
if not GUARD:
    log("summary:", json.dumps({k: {t: (v[t]["right"], v[t]["n"]) for t in v} for k, v in results.items()}))
log("SESSION DONE. Run the notebook again to carry on training from this step.")
upload(["log"], "GRPO: done")
