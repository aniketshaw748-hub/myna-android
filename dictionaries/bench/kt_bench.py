"""Letter-by-letter guessing ("Bigger likely keys", anchored key-target resizing) on top of aim offsets.

For a tap on a letter, the typed letter is no longer simply the key under the (aim-corrected) tap:
  - a tap inside the central ANCHOR fraction of a key (in both directions) always gives that key;
  - otherwise each letter scores  -((dx/keyW)^2 + (dy/keyH)^2) / (2 SIGMA^2)  +  LAMBDA * ln P(letter | word so far)
    and the best one is typed. P comes from a prefix table of the dictionaries (top TOP_WORDS words by frequency,
    each weighted by its dictionary probability), smoothed; prefixes longer than MAX_DEPTH use the last MAX_DEPTH
    letters' table only if present, else no language term (KtModel mirrors MynaKeyTargets.kt).
The decoder then gets the aim-corrected taps and these typed letters (aim assist decides as shipped).

Base: Myna as of this commit (static 0.1 + offsets learned from 200 taps, aim assist). Same users and taps for every
variant. Usage: python kt_bench.py sweep  (dev)   |   python kt_bench.py report  (held-out)
"""
import collections
import itertools
import math
import sys
import time

import numpy as np

import aim_offsets_bench as O

B, A, H = O.B, O.A, O.H
SIGMA = 0.35          # same touch model as aim assist (MYNA_AIM_SIGMA), key sizes
TOP_WORDS = 60000
MAX_DEPTH = 8
SMOOTH = 0.02         # share of probability spread evenly over the 26 letters


class KtModel:
    """P(next letter | prefix) from the dictionary: prefix -> 26 weights (only prefixes up to MAX_DEPTH letters)."""

    def __init__(self, uni):
        t = collections.defaultdict(lambda: np.zeros(26))
        for w, p in sorted(uni.items(), key=lambda kv: -kv[1])[:TOP_WORDS]:
            wt = 2 ** (p / 8)
            for i, c in enumerate(w[:MAX_DEPTH + 1]):
                if i > MAX_DEPTH:
                    break
                t[w[:i]][ord(c) - 97] += wt
        self.t = dict(t)

    def logp(self, prefix):
        v = self.t.get(prefix[:MAX_DEPTH]) if len(prefix) <= MAX_DEPTH else None
        if v is None or v.sum() == 0:
            return None
        p = v / v.sum()
        return np.log((1 - SMOOTH) * p + SMOOTH / 26)


def kt_letters(taps, kt, lam, anchor, first_letter):
    """Typed letters for aim-corrected taps. anchor: central fraction of a key that always gives that key."""
    raw = O.hit(taps)
    out = np.empty(len(taps), int)
    prefix = ""
    for i, t in enumerate(taps):
        k0 = raw[i]
        d = t - B.CENTER[k0]
        if abs(d[0]) < anchor / 2 and abs(d[1]) < anchor / 2 * H or (i == 0 and not first_letter):
            k = k0
        else:
            lp = kt.logp(prefix)
            if lp is None:
                k = k0
            else:
                dd = t[None] - B.CENTER
                ll = -(dd[:, 0] ** 2 + (dd[:, 1] / H) ** 2) / (2 * SIGMA ** 2)
                k = int((ll + lam * lp).argmax())
        out[i] = k
        prefix += chr(97 + k)
    return out


_KT = {}


def decode_kt(taps, prev, lex, bigrams, model, params):
    lam, anchor, first = params
    shifted = model.shift(taps)
    if lam == 0:
        lit = O.hit(shifted)
    else:
        kt = _KT.get(id(lex))
        if kt is None:
            kt = _KT[id(lex)] = KtModel(lex.uni)
        lit = kt_letters(shifted, kt, lam, anchor, first)
    return lit, O.decide(O.Word(shifted, lit, prev, lex, bigrams))


def evaluate(sents, warm, lex, bigrams, sigma, seed, biased, kts):
    rng = np.random.default_rng(seed)
    offs = O.make_user(rng, biased)
    model = O.Offsets(0.1, 2, 10.0, 30.0)
    O.warm_up(model, warm, lex, bigrams, np.random.default_rng(seed + 1000), offs, sigma, 200)
    res = collections.defaultdict(collections.Counter)
    for s in sents:
        prev = "<s>"
        for target in s.split():
            if not target.isalpha():
                prev = target
                continue
            taps = O.tap_word(rng, target, offs, sigma)
            for name, params in kts.items():
                lit, out = decode_kt(taps, prev, lex, bigrams, model, params)
                O.tally(res[name], target, "".join(chr(97 + k) for k in lit), out, lex.uni)
            prev = target
    return res


_LEXES = None


def _job(args):
    global _LEXES
    O.low_priority()
    if _LEXES is None:
        _LEXES = O.load()
    split, si, biased, sigma, seed, kts = args
    name, sents, warm, kind = O.sets(split)[si]
    lex, bigrams = _LEXES[kind]
    r = evaluate(sents, warm, lex, bigrams, sigma, seed, biased, kts)
    return (name, biased, sigma), {k: dict(v) for k, v in r.items()}


def run(split, conds, seeds, kts, workers=4):
    import multiprocessing as mp
    n_sets = len(O.sets(split))
    jobs = [(split, si, b, sg, seed, kts) for si in range(n_sets) for b, sg in conds for seed in seeds]
    res = collections.OrderedDict(((O.sets(split)[si][0], b, sg), collections.defaultdict(collections.Counter))
                                  for si in range(n_sets) for b, sg in conds)
    with mp.Pool(workers) as pool:
        for key, r in pool.imap_unordered(_job, jobs):
            for k, st in r.items():
                res[key][k].update(st)
    return res


def table(f, res, keys):
    f.write("| set | users | tap sigma | " + " | ".join(keys) + " |\n|" + "---|" * (3 + len(keys)) + "\n")
    for (n, b, s), agg in res.items():
        f.write(f"| {n} | {'biased' if b else 'centred'} | {s} | "
                + " | ".join(f"{O.pct(agg[k]):.2f} ({agg[k]['broke']})" for k in keys) + " |\n")


CONDS = [(True, 0.2), (True, 0.3), (True, 0.4), (False, 0.2), (False, 0.3)]


def sweep():
    t0 = time.time()
    kts = {"off": (0.0, 0.6, True)}
    for lam, anchor, first in itertools.product((0.25, 0.5, 1.0), (0.4, 0.6, 0.8), (True, False)):
        kts[f"l{lam} a{anchor}{'' if first else ' no1st'}"] = (lam, anchor, first)
    res = run("dev", CONDS, O.SEEDS_DEV, kts)
    keys = list(kts)
    rows = []
    for k in keys[1:]:
        d = {c: O.pct(res[c][k]) - O.pct(res[c]["off"]) for c in res}
        careful = min(v for (n, b, s), v in d.items() if not b and s == 0.2)
        mean = np.mean(list(d.values()))
        rows.append((careful >= -0.3, mean, careful, k, d))
    rows.sort(key=lambda r: (not r[0], -r[1]))
    with open(O.HERE / "kt_sweep.md", "w", encoding="utf-8") as f:
        f.write(f"# Bigger likely keys, dev sweep (users {O.SEEDS_DEV}), base = aim offsets (static 0.1 + learned)\n\n"
                "Rows: change in word accuracy vs off, points. Limit: careful (centred, sigma 0.2) loses at most 0.3.\n\n")
        cols = list(res)
        f.write("| meets limit | mean change | worst careful | variant | " + " | ".join(
            f"{n[:12]} {'b' if b else 'c'}{s}" for n, b, s in cols) + " |\n|" + "---|" * (4 + len(cols)) + "\n")
        for ok, mean, careful, k, d in rows:
            f.write(f"| {'yes' if ok else 'no'} | {mean:+.2f} | {careful:+.2f} | {k} | " + " | ".join(f"{d[c]:+.2f}" for c in cols) + " |\n")
        f.write("\n## Raw\n\n")
        table(f, res, keys)
    for r in rows[:8]:
        print(r[0], round(r[1], 2), round(r[2], 2), r[3])
    print(f"done {time.time()-t0:.0f}s")


CHOSEN = (0.5, 0.8, True)


def report():
    t0 = time.time()
    kts = {"off": (0.0, 0.6, True), "on": CHOSEN}
    conds = CONDS + [(False, 0.4)]
    res = run("test", conds, O.SEEDS_TEST, kts)
    with open(O.HERE / "kt_report.md", "w", encoding="utf-8") as f:
        f.write(f"# Bigger likely keys, held-out (users {O.SEEDS_TEST}); lambda {CHOSEN[0]}, anchor {CHOSEN[1]}, "
                f"first letter {'on' if CHOSEN[2] else 'off'}; base = aim offsets (static 0.1 + learned)\n\n"
                "Cells: word accuracy % (false corrections); typed-right = words whose typed letters were all right.\n\n")
        f.write("| set | users | tap sigma | off | on | change | typed-right off -> on |\n|---|---|---|---|---|---|---|\n")
        for (n, b, s), agg in res.items():
            a, o = agg["off"], agg["on"]
            f.write(f"| {n} | {'biased' if b else 'centred'} | {s} | {O.pct(a):.2f} ({a['broke']}) | {O.pct(o):.2f} ({o['broke']}) | "
                    f"{O.pct(o) - O.pct(a):+.2f} | {a['lit_ok']} -> {o['lit_ok']} of {a['n']} |\n")
    print(open(O.HERE / "kt_report.md", encoding="utf-8").read())
    print(f"done {time.time()-t0:.0f}s")


if __name__ == "__main__":
    {"sweep": sweep, "report": report}[sys.argv[1]]()
