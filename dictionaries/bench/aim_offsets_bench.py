"""Aim offsets: thumb correction (static) and learned personal offsets, on top of the shipped aim assist (Myna 2.3.1).

Users do not tap key centres: on a phone most land below the centre (thumbs) and a little toward the thumb's side,
by an amount that varies per person and per row. This bench simulates such users and compares:

  shipped     Myna 2.3.1: aim assist (sigma 0.35, proximity x0.75, cap 3, margin 2 nats, min length 2), taps used as is
  native-tpc  HeliBoard's own mechanism (touchPositionCorrectionData): the decoder's key centres move down by the
              static offset (ProximityInfo sweet spots), but the key under the finger (the typed letters) is unchanged
  static      Myna: every tap is moved up by the static offset before the key is chosen and before decoding
  learned     static + personal offsets learned from 200 taps of kept words (MynaAimOffsets.kt, same math)

Key detection is by key rectangles (row = band of height H, edge keys stretched), like HeliBoard's KeyDetector, not
the nearest centre as in bench.py: row-boundary misses are exactly what this is about. The decoder and the decision are
aim_bench.py's (native touch cost + MynaAimAssist rule). Taps that fall below the bottom letter row are clipped to it
(on the phone they would hit the space bar and split the word, which this bench does not count, so the real gain on the
bottom row is larger than shown).

Units: x and y in key widths internally (keys are B.H = 1.4 widths tall, row pitch); offsets are kept in key widths
(x) and key heights (y), the units MynaAimOffsets.kt stores.

Needs design/keyboard-research/bench (bench.py, aim_bench.py, dictparse.py, data/) next to keyboard-src.
Usage: python aim_offsets_bench.py sweep [static]   # dev sentences 150..299 -> aim_offsets_sweep.md
       python aim_offsets_bench.py report           # held-out sentences, chosen constants -> aim_offsets_report.md
"""
import collections
import ctypes
import itertools
import math
import sys
import time
from pathlib import Path

import numpy as np

HERE = Path(__file__).parent
REPO = HERE.parents[1]
RESEARCH = Path(r"C:\Claude\voice-bubble\design\keyboard-research\bench")
sys.path.insert(0, str(RESEARCH))
import aim_bench as A  # noqa: E402
import bench as B  # noqa: E402

# the dictionaries this tree ships
A.NEW_DICTS = REPO / "app" / "src" / "main" / "assets" / "dicts"

H = B.H
NROWS = 3
ROW_LEN = [len(r) for r in B.ROWS]
LETTER_ROW = np.zeros(26, int)
for _r, _row in enumerate(B.ROWS):
    for _ch in _row:
        LETTER_ROW[ord(_ch) - 97] = _r
KB_WIDTH = 10.0

# shipped aim assist (scoring_params.cpp / MynaAimAssist.kt, Myna 2.3.1)
SHIPPED = (0.35, 0.75, 3.0)
MARGIN, MINLEN = 2.0, 2


def low_priority():
    try:
        ctypes.windll.kernel32.SetPriorityClass(ctypes.windll.kernel32.GetCurrentProcess(), 0x4000)  # BELOW_NORMAL
    except Exception:
        pass


# ---------------- key detection by rectangles (KeyDetector) ----------------
def hit(taps):
    """Key under each tap: row band by y, key by x within the row; edge keys take the space beyond them."""
    rows = np.clip(np.floor(taps[:, 1] / H).astype(int), 0, NROWS - 1)
    out = np.empty(len(taps), int)
    for i, (x, r) in enumerate(zip(taps[:, 0], rows)):
        k = int(np.clip(math.floor(x - (B.XOFF[r] - 0.5)), 0, ROW_LEN[r] - 1))
        out[i] = ord(B.ROWS[r][k]) - 97
    return out


# ---------------- simulated users ----------------
def make_user(rng, biased):
    """Per-key offsets (26, 2) in key widths. Biased: lands low by 0.15-0.3 key heights (+-0.04 per row), toward the
    thumb's side by up to 0.12 key widths (two thumbs, 70%: left half to the left, right half to the right; one thumb:
    everything toward that side), plus a little per-key scatter. Centred: no offsets (careful typing)."""
    if not biased:
        return np.zeros((26, 2))
    dy = rng.uniform(0.15, 0.30)
    dy_row = dy + rng.normal(0, 0.04, NROWS)
    a = rng.uniform(0.0, 0.12)
    one_thumb = rng.random() < 0.3
    side = rng.choice([-1, 1])
    offs = np.zeros((26, 2))
    for k in range(26):
        sx = side * a if one_thumb else (-a if B.CENTER[k, 0] < KB_WIDTH / 2 else a)
        offs[k, 0] = sx + rng.normal(0, 0.04)
        offs[k, 1] = (dy_row[LETTER_ROW[k]] + rng.normal(0, 0.03)) * H
    return offs


def tap_word(rng, w, offs, sigma):
    idx = np.array([ord(c) - 97 for c in w])
    return B.CENTER[idx] + offs[idx] + rng.normal(0, sigma, (len(w), 2))


# ---------------- the offsets model (mirror of MynaAimOffsets.kt) ----------------
class Offsets:
    """Running means at three levels, each shrunk toward the one above by pseudo-taps: all taps (toward the static
    prior, K_ROW), each row (toward all taps, K_ROW; a row with no letters, like the space row, gets the all-taps value),
    each row x column band (toward its row, K_BAND). Samples further than GATE (key sizes) from the key centre are
    ignored, the estimate is clamped to CLAMP, counts stop at N_MAX (after that each mean is a slow moving average)."""

    def __init__(self, static_y, cols, k_row, k_band, gate=0.75, clamp=0.35, n_max=400):
        self.static_y, self.cols, self.k_row, self.k_band = static_y, cols, k_row, k_band
        self.gate, self.clamp, self.n_max = gate, clamp, n_max
        self.n_all = 0.0
        self.m_all = np.zeros(2)
        self.n_row = np.zeros(NROWS)
        self.m_row = np.zeros((NROWS, 2))
        self.n_band = np.zeros((NROWS, cols))
        self.m_band = np.zeros((NROWS, cols, 2))
        self.learned = 0

    def band(self, x):
        return int(np.clip(math.floor(x / KB_WIDTH * self.cols), 0, self.cols - 1))

    def estimate(self, r, c):
        """(dx key widths, dy key heights) by which the user's taps sit off the key centres in this row / band."""
        prior = np.array([0.0, self.static_y])
        o_all = (self.k_row * prior + self.n_all * self.m_all) / (self.k_row + self.n_all)
        o_row = (self.k_row * o_all + self.n_row[r] * self.m_row[r]) / (self.k_row + self.n_row[r])
        o = (self.k_band * o_row + self.n_band[r, c] * self.m_band[r, c]) / (self.k_band + self.n_band[r, c])
        return np.clip(o, -self.clamp, self.clamp)

    def learn(self, r, c, dx, dy):
        if abs(dx) > self.gate or abs(dy) > self.gate:
            return
        d = np.array([dx, dy])
        self.n_all = min(self.n_all + 1, self.n_max)
        self.m_all += (d - self.m_all) / self.n_all
        self.n_row[r] = min(self.n_row[r] + 1, self.n_max)
        self.m_row[r] += (d - self.m_row[r]) / self.n_row[r]
        self.n_band[r, c] = min(self.n_band[r, c] + 1, self.n_max)
        self.m_band[r, c] += (d - self.m_band[r, c]) / self.n_band[r, c]
        self.learned += 1

    def shift(self, taps):
        """Taps moved by minus the estimate of the row / band their raw position falls in (as on the phone)."""
        out = taps.copy()
        rows = np.clip(np.floor(taps[:, 1] / H).astype(int), 0, NROWS - 1)
        for i, (x, r) in enumerate(zip(taps[:, 0], rows)):
            o = self.estimate(r, self.band(x))
            out[i, 0] -= o[0]
            out[i, 1] -= o[1] * H
        return out


class Static(Offsets):
    def __init__(self, static_y):
        super().__init__(static_y, 1, 1.0, 1.0)


# ---------------- decoding ----------------
class Word(A.Word):
    """aim_bench.Word with the typed letters (lit_idx) and the decoder's view of the taps given separately."""

    def __init__(self, taps_cost, lit_idx, prev, lex, bigrams, center_shift_y=0.0):
        L = len(taps_cost)
        self.L = L
        self.literal = "".join(chr(97 + k) for k in lit_idx)
        self.ok = L in lex.by_len
        if not self.ok:
            return
        ws, arr, up, index = lex.by_len[L]
        pos = np.arange(L)
        prox_ok = B.edge_dist(taps_cost) < 1.2  # proximity chars: the tap against key rectangles (no sweet spots)
        lit_ok = np.zeros((L, 26), bool)
        lit_ok[pos, lit_idx] = True
        reach = prox_ok | lit_ok
        # only words with at most one letter out of reach can win (the native search's edit limit): drop the rest first
        sel = np.nonzero((~reach[pos, arr]).sum(1) <= (L if L == 1 else 1))[0]
        arr = arr[sel]
        self.ws = [ws[j] for j in sel]
        self.index = {w: i for i, w in enumerate(self.ws)}
        centres = B.CENTER.copy()
        centres[:, 1] += center_shift_y  # native sweet spots: the decoder's key centres moved down
        d = taps_cost[:, None, :] - centres[None]
        self.e2 = (d[..., 0] ** 2 + d[..., 1] ** 2 / H ** 2)[pos, arr]
        nonlit = arr != lit_idx[None, :]
        self.isprox = prox_ok[pos, arr] & nonlit
        self.isedit = (~prox_ok[pos, arr]) & nonlit
        self.keep = np.ones(len(sel), bool)
        p = up[sel].copy()
        for w2, bp in bigrams.get(prev, {}).items():
            j = self.index.get(w2)
            if j is not None:
                p[j] = bp
        self.lang = A.DISTANCE_WEIGHT_LANGUAGE * (255 - p) / 255
        self.lit_j = self.index.get(self.literal)
        self.ed = nonlit.sum(1)
        self.ok = len(sel) > 0


def decide(w):
    if not w.ok:
        return w.literal
    cost = A.aim_cost(w, *SHIPPED)
    if w.lit_j is None:
        return A.nonword_decide(w, cost)
    alt, gap, _ = A.aim_gap(w, cost)
    return alt if alt is not None and w.L >= MINLEN and gap >= MARGIN else w.literal


def decode(taps, prev, lex, bigrams, variant, model):
    """(typed letters, output word)."""
    if variant == "shipped":
        lit = hit(taps)
        return lit, decide(Word(taps, lit, prev, lex, bigrams))
    if variant == "native-tpc":
        lit = hit(taps)  # the key detector does not use the correction data
        return lit, decide(Word(taps, lit, prev, lex, bigrams, center_shift_y=model.static_y * H))
    shifted = model.shift(taps)
    lit = hit(shifted)
    return lit, decide(Word(shifted, lit, prev, lex, bigrams))


def learn_word(model, taps, out):
    """A kept word, letters 1:1 with taps: each tap's offset from the intended key's centre, filed under the row / band
    of the raw tap (MynaAim does the same with the committed word)."""
    for t, ch in zip(taps, out):
        k = ord(ch) - 97
        r_raw = int(np.clip(math.floor(t[1] / H), 0, NROWS - 1))
        model.learn(r_raw, model.band(t[0]), t[0] - B.CENTER[k, 0], (t[1] - B.CENTER[k, 1]) / H)


def warm_up(model, sents, lex, bigrams, rng, offs, sigma, n_taps):
    """Type (learning online, like the phone) until n_taps taps of kept words were learned."""
    for _ in range(20):
        for s in sents:
            prev = "<s>"
            for target in s.split():
                if not target.isalpha():
                    prev = target
                    continue
                taps = tap_word(rng, target, offs, sigma)
                _, out = decode(taps, prev, lex, bigrams, "learned", model)
                if out == target:  # kept; a wrong word would be fixed by the user and teaches nothing
                    learn_word(model, taps, out)
                prev = target
                if model.learned >= n_taps:
                    return


def tally(st, target, literal, out, uni):
    st["n"] += 1
    st["ok"] += out == target
    st["lit_ok"] += literal == target
    st["broke"] += literal == target and out != target
    if literal != target and literal in uni:
        st["rw"] += 1
        st["rw_fixed"] += out == target


def make_model(params):
    """params: static offset (float) or (static, cols, k_row, k_band)."""
    return Static(params) if isinstance(params, float) else Offsets(*params)


def evaluate(sents, warm_sents, lex, bigrams, sigma, seed, biased, configs, n_learn=200):
    """configs: {name: (variant, model factory)}. One user, the same taps for every config."""
    rng = np.random.default_rng(seed)
    offs = make_user(rng, biased)
    models = {}
    for name, (variant, params) in configs.items():
        m = make_model(params)
        if variant == "learned":
            warm_up(m, warm_sents, lex, bigrams, np.random.default_rng(seed + 1000), offs, sigma, n_learn)
        models[name] = m
    res = collections.defaultdict(collections.Counter)
    for s in sents:
        prev = "<s>"
        for target in s.split():
            if not target.isalpha():
                prev = target
                continue
            taps = tap_word(rng, target, offs, sigma)
            for name, (variant, _) in configs.items():
                lit, out = decode(taps, prev, lex, bigrams, variant, models[name])
                tally(res[name], target, "".join(chr(97 + k) for k in lit), out, lex.uni)
            prev = target
    return res, models


def sets(split):
    def lines(p):
        return [s for s in p.read_text(encoding="utf-8").split("\n") if s.strip()]
    news, phinc = lines(B.DATA / "en_news_test.txt"), lines(B.DATA / "hi_test.txt")
    chat, cmu = lines(RESEARCH / "en_chat.txt"), lines(B.DATA / "hi_chat_test.txt")
    # (name, reported sentences, warm-up sentences for learning, dictionaries); warm-up never overlaps the reported text
    if split == "dev":
        return [("English news", news[150:300], news[:150], "en"),
                ("Hinglish tweets (PHINC)", phinc[150:300], phinc[:150], "mixed")]
    return [("English news", news[:150], news[150:300], "en"),
            ("English chat", chat, news[150:300], "en"),
            ("Hinglish tweets (PHINC)", phinc[:150], phinc[150:300], "mixed"),
            ("Hinglish chat (CMU DoG)", cmu, phinc[150:300], "mixed")]


def pct(st):
    return 100 * st["ok"] / max(st["n"], 1)


def load():
    kinds = A.dict_kinds(A.NEW_DICTS)
    return {k: (B.Lexicon(v[0]), v[1]) for k, v in kinds.items()}


_LEXES = None


def _job(args):
    global _LEXES
    low_priority()
    if _LEXES is None:
        _LEXES = load()
    split, si, biased, sigma, seed, configs = args
    name, sents, warm, kind = sets(split)[si]
    lex, bigrams = _LEXES[kind]
    r, _ = evaluate(sents, warm, lex, bigrams, sigma, seed, biased, configs)
    return (name, biased, sigma), {k: dict(v) for k, v in r.items()}


def run_grid(split, conds, seeds, configs, label, t0, workers=4):
    """Runs every (set, condition, user) as its own job on a few low-priority worker processes."""
    import multiprocessing as mp
    jobs = [(split, si, b, sg, seed, configs) for si in range(len(sets(split))) for b, sg in conds for seed in seeds]
    res = collections.OrderedDict()
    for si in range(len(sets(split))):
        for b, sg in conds:
            res[(sets(split)[si][0], b, sg)] = collections.defaultdict(collections.Counter)
    with mp.Pool(workers) as pool:
        for key, r in pool.imap_unordered(_job, jobs):
            for k, st in r.items():
                res[key][k].update(st)
    for (n, b, sg), agg in res.items():
        print(f"{label} {n} {'biased' if b else 'centred'} {sg}: "
              + ", ".join(f"{k} {pct(v):.2f}/{v['broke']}" for k, v in agg.items()), flush=True)
    print(f"{label} done {time.time()-t0:.0f}s", flush=True)
    return res


def write_table(f, res, keys):
    f.write("| set | users | tap sigma | " + " | ".join(keys) + " |\n|" + "---|" * (3 + len(keys)) + "\n")
    for (n, b, s), agg in res.items():
        f.write(f"| {n} | {'biased' if b else 'centred'} | {s} | "
                + " | ".join(f"{pct(agg[k]):.2f} ({agg[k]['broke']})" for k in keys) + " |\n")


# ---------------- sweep (dev) ----------------
SWEEP_STATIC = (0.05, 0.1, 0.15, 0.2, 0.25)
SWEEP_LEARN = list(itertools.product((1, 2, 3), (10.0, 30.0), (10.0, 30.0)))  # cols, k_row, k_band
SEEDS_DEV = (21, 22, 23, 24)


def sweep():
    low_priority()
    t0 = time.time()
    if "--learn-only" not in sys.argv:
        configs = {"shipped": ("shipped", 0.0)}
        for s in SWEEP_STATIC:
            configs[f"static {s}"] = ("static", s)
        for s in SWEEP_STATIC[1::2]:
            configs[f"tpc {s}"] = ("native-tpc", s)
        res = run_grid("dev", [(True, 0.2), (True, 0.3), (True, 0.4), (False, 0.2), (False, 0.3)],
                       SEEDS_DEV, configs, "static", t0)
        with open(HERE / "aim_offsets_sweep.md", "w", encoding="utf-8") as f:
            f.write(f"# Aim offsets sweep, dev sentences 150..299, users (seeds) {SEEDS_DEV}\n\n"
                    "Cells: word accuracy % (false corrections). static = tap moved up before key detection and decoding; "
                    "tpc = HeliBoard's touch position correction (decoder key centres moved down only). Offsets in key heights.\n\n"
                    "## Static offset\n\n")
            write_table(f, res, list(configs))
    static = float(sys.argv[2]) if len(sys.argv) > 2 and not sys.argv[2].startswith("--") else CHOSEN_STATIC
    configs = {"static": ("static", static)}
    for cols, kr, kb in SWEEP_LEARN:
        configs[f"c{cols} kr{kr:g} kb{kb:g}"] = ("learned", (static, cols, kr, kb))
    res2 = run_grid("dev", [(True, 0.2), (True, 0.3), (True, 0.4), (False, 0.2), (False, 0.3)],
                    SEEDS_DEV, configs, "learn", t0)
    with open(HERE / "aim_offsets_sweep.md", "a", encoding="utf-8") as f:
        f.write(f"\n## Learned offsets after 200 kept taps (static {static}; c = column bands, kr / kb = pseudo-taps "
                "toward the static prior / the row)\n\n")
        write_table(f, res2, list(configs))
    print("wrote aim_offsets_sweep.md", f"{time.time()-t0:.0f}s")


# ---------------- report (held-out) ----------------
CHOSEN_STATIC = 0.1
CHOSEN_LEARN = dict(cols=2, k_row=10.0, k_band=30.0)
SEEDS_TEST = (11, 12, 13, 14, 15, 16)


def report():
    low_priority()
    t0 = time.time()
    s, c = CHOSEN_STATIC, CHOSEN_LEARN
    configs = {
        "shipped 2.3.1": ("shipped", 0.0),
        "HeliBoard tpc (decoder only)": ("native-tpc", s),
        "static": ("static", s),
        "static + learned (200 taps)": ("learned", (s, c["cols"], c["k_row"], c["k_band"])),
    }
    conds = [(True, 0.2), (True, 0.3), (True, 0.4), (False, 0.2), (False, 0.3), (False, 0.4)]
    res = run_grid("test", conds, SEEDS_TEST, configs, "report", t0)
    with open(HERE / "aim_offsets_report.md", "w", encoding="utf-8") as f:
        f.write(f"# Aim offsets, held-out sentences\n\nstatic {CHOSEN_STATIC} key heights; learning {CHOSEN_LEARN}; "
                f"users (seeds) {SEEDS_TEST}; biased = lands 0.15-0.3 key heights low and toward the thumb, centred = no "
                "offset.\n\nCells: word accuracy % (false corrections = the right letters were typed and the keyboard "
                "changed them).\n\n")
        write_table(f, res, list(configs))
    print("wrote aim_offsets_report.md", f"{time.time()-t0:.0f}s")


if __name__ == "__main__":
    {"sweep": sweep, "report": report}[sys.argv[1] if len(sys.argv) > 1 else "sweep"]()
