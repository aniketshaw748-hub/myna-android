"""Today's dictionaries vs Myna's rebuilt ones, with today's decoder rule (heli45 = HeliBoard's scoring at Myna's
autocorrect confidence 0.45), read straight from the .dict files.

Needs the tap-typing benchmark from the keyboard research (bench.py, dictparse.py and its data/ folder); pass its
folder with --bench (default: ..\\..\\..\\design\\keyboard-research\\bench next to keyboard-src).

Sets (none of them used to build the new frequencies):
  English news    data/en_news_test.txt   Leipzig eng_news_2020 (the new English list uses the 2024 and 2018 corpora)
  English chat    en_chat.txt             hand-written
  Hinglish tweets data/hi_test.txt        PHINC test split (build_hi.py leaves these 300 sentences out)
  Hinglish chat   data/hi_chat_test.txt   CMU Hinglish DoG test split (build_hi.py reads only train + validation)

English sets use the English dictionary alone; Hinglish sets use English + Hinglish together (a word's value is
the higher of the two, bigrams from both), the way Myna's English layout with Hinglish on works. A names_en.dict
in a dict folder is added to both.

Usage: python dict_bench.py <old dict dir> <new dict dir> [--seeds 11,12,13] [--sigmas 0.2,0.3,0.4] [--out file.md]
       [--hi <alternative main_hi-Latn.dict for the new side>]
"""
import collections
import sys
import time
from pathlib import Path

import numpy as np

args = sys.argv[1:]


def opt(name, default=None):
    return args[args.index(name) + 1] if name in args else default


BENCH = Path(opt("--bench", Path(__file__).resolve().parents[3] / "design" / "keyboard-research" / "bench"))
sys.path.insert(0, str(BENCH))
import bench  # noqa: E402
import dictparse  # noqa: E402


def load(path):
    _, _, uni, bi = dictparse.read_dict(str(path))
    u = {}
    for w, (p, _) in uni.items():
        lw = w.lower()
        if lw.isascii() and lw.isalpha():
            u[lw] = max(u.get(lw, 0), p)
    b = collections.defaultdict(dict)
    for a, d in bi.items():
        for w2, p in d.items():
            la, lw2 = a.lower(), w2.lower()
            b[la][lw2] = max(p, b[la].get(lw2, 0))
    return u, b


def merge(*pairs):
    u, b = {}, collections.defaultdict(dict)
    for uu, bb in pairs:
        for w, p in uu.items():
            u[w] = max(u.get(w, 0), p)
        for a, d in bb.items():
            for w2, p in d.items():
                b[a][w2] = max(p, b[a].get(w2, 0))
    return u, b


def run(sentences, lex, bigrams, sigma, seed):
    """heli45 only; the same seed gives the same taps whatever the dictionary."""
    rng = np.random.default_rng(seed)
    offs = bench.make_user(rng)
    st = collections.Counter()
    for s in sentences:
        prev = "<s>"
        for w in s.split():
            if not w.isalpha():
                prev = w
                continue
            taps = bench.tap_word(rng, w, offs, sigma)
            lit = "".join(chr(97 + k) for k in bench.nearest(taps))
            out = bench.heli_decode(taps, prev, lex, bigrams, 0.45) or lit
            st["n"] += 1
            st["ok"] += out == w
            if lit == w and out != w:
                st["broke"] += 1
            if lit != w and out == w:
                st["fixed"] += 1
            if w not in lex.uni:
                st["oov"] += 1
            prev = w
    return st


def main():
    old_dir, new_dir = Path(args[0]), Path(args[1])
    seeds = [int(x) for x in opt("--seeds", "11,12,13").split(",")]
    sigmas = [float(x) for x in opt("--sigmas", "0.2,0.3,0.4").split(",")]
    out = Path(opt("--out", "dict_results_raw.md"))
    t0 = time.time()
    dicts = {}
    for tag, d in (("today", old_dir), ("new", new_dir)):
        en = load(d / opt("--en-name", "main_en-US.dict"))
        hi_path = Path(opt("--hi")) if tag == "new" and opt("--hi") else d / "main_hi-Latn.dict"
        hi = load(hi_path)
        names = load(d / "names_en.dict") if (d / "names_en.dict").exists() else ({}, {})
        dicts[tag] = {"en": merge(en, names), "mixed": merge(en, hi, names)}
        print(tag, "en words", len(dicts[tag]["en"][0]), "en+hi words", len(dicts[tag]["mixed"][0]), f"{time.time()-t0:.0f}s")
    read = lambda p: [s for s in p.read_text(encoding="utf-8").split("\n") if s.strip()]
    sets = [
        ("English news (Leipzig 2020)", read(bench.DATA / "en_news_test.txt"), "en"),
        ("English chat (hand-written)", read(BENCH / "en_chat.txt"), "en"),
        ("English news, Hinglish on", read(bench.DATA / "en_news_test.txt"), "mixed"),
        ("English chat, Hinglish on", read(BENCH / "en_chat.txt"), "mixed"),
        ("Hinglish tweets (PHINC test split)", read(bench.DATA / "hi_test.txt"), "mixed"),
    ]
    if (bench.DATA / "hi_chat_test.txt").exists():
        sets.append(("Hinglish chat (CMU DoG test split)", read(bench.DATA / "hi_chat_test.txt"), "mixed"))
    only = opt("--only")
    if only:
        sets = [s for s in sets if only.lower() in s[0].lower()]
    lexes = {(tag, kind): (bench.Lexicon(dicts[tag][kind][0]), dicts[tag][kind][1])
             for tag in dicts for kind in ("en", "mixed")}
    rows = []
    for name, sents, kind in sets:
        for sigma in sigmas:
            res = {}
            for tag in ("today", "new"):
                lex, bi = lexes[(tag, kind)]
                agg = collections.Counter()
                for seed in seeds:
                    agg.update(run(sents, lex, bi, sigma, seed))
                res[tag] = agg
            rows.append((name, sigma, res))
            t, n = res["today"], res["new"]
            print(f"{name:38s} sigma {sigma}: today {100*t['ok']/t['n']:.2f}%  new {100*n['ok']/n['n']:.2f}%  "
                  f"(n={t['n']}, {time.time()-t0:.0f}s)", flush=True)
    with open(out, "w", encoding="utf-8") as f:
        f.write(f"Seeds {seeds}; decoder heli45; today = {old_dir}; new = {new_dir}"
                + (f" (Hinglish {opt('--hi')})" if opt("--hi") else "") + "\n\n")
        f.write("| set | sigma | words | today | new | change | fixed/broke today | fixed/broke new | not in dict today | not in dict new |\n")
        f.write("|---|---|---|---|---|---|---|---|---|---|\n")
        for name, sigma, res in rows:
            t, n = res["today"], res["new"]
            ta, na = 100 * t["ok"] / t["n"], 100 * n["ok"] / n["n"]
            f.write(f"| {name} | {sigma} | {t['n']} | {ta:.2f} | {na:.2f} | {na-ta:+.2f} | {t['fixed']}/{t['broke']} | "
                    f"{n['fixed']}/{n['broke']} | {t['oov']} | {n['oov']} |\n")
    print("wrote", out)


if __name__ == "__main__":
    main()
