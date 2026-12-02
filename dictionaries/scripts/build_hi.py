# SPDX-License-Identifier: GPL-3.0-only
"""Builds Myna's Hinglish (Hindi in English letters) dictionary:
wordlists/main_hi_Latn.combined.gz -> assets/dicts/main_hi-Latn.dict

Every word comes from real romanised Hindi / code-mixed text, with its frequency there. Each spelling is its own
word with its own frequency ("nahi", "nhi" and "nahin" are three words), so the way people really type ranks
first. Sources (see ../SOURCES.md for links and licences), weighted towards chat:

  human-written                                       weight
  CMU Hinglish DoG (chat about films), train+valid     0.30   CC BY-SA 3.0 / GFDL
  PHINC (tweets), minus the 300 benchmark sentences    0.25   CC BY 4.0
  HinGE (human-written Hinglish sentences)             0.10   CC BY 4.0
  Hinglish-TOP (human + generated assistant queries)   0.05   Apache-2.0
  Dakshina romanised Wikipedia sentences               0.05   CC BY-SA 4.0
  Dakshina Hindi Wikipedia, spelled out with the       0.10   CC BY-SA 4.0
    romanisations Dakshina's annotators wrote
  generated
  Hinglish Everyday Conversations (GPT-4o-mini chat)   0.15   MIT     (frequencies only, never admits a word)

A word gets in when people wrote it: twice in the human-written text, or once in two of those sources, or once
anywhere when simple spelling rules derive it from a common word (nahi -> nhi, bahut -> bht, kyun -> kyu), or as a
Dakshina romanisation of a common Hindi word. English words stay in the English dictionary; only the English words
code-mixed text uses most go in here too (--english), so that "movie dekhi" and "time pass" have next-word data and
the two languages do not fight over every English word.

    python build_hi.py --data <folder fetch.py filled> [--english top|all|none] [--english-top N] [--out-dict path]
"""
from __future__ import annotations

import argparse
import collections
import csv
import gzip
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import common  # noqa: E402

HERE = Path(__file__).parent
WEIGHTS = {"cmu": 0.30, "phinc": 0.25, "hinge": 0.10, "top": 0.05, "dak_sent": 0.05, "dak_wiki": 0.10, "everyday": 0.15}
SINGLE_LETTERS = set("hkmrnvyu")
HUMAN = ("cmu", "phinc", "hinge", "top", "dak_sent")
BIGRAMS_PER_WORD = 12
ASCII_WORD = re.compile(r"[a-z]+(?:'[a-z]+)?")
RUN3 = re.compile(r"(.)\1\1+")
csv.field_size_limit(1 << 30)


def clean(s: str) -> list[str]:
    """Lower case, no links/@names/#tags, letters only; letters held for effect ("yaaaar") cut to two."""
    s = s.lower().translate(common.APOS)
    s = re.sub(r"https?://\S+|www\.\S+|@\w+|#\w+|&\w+;", " ", s)
    return [RUN3.sub(r"\1\1", w) for w in ASCII_WORD.findall(s)]


def prep_clean(s: str) -> str:
    """The benchmark's own cleaning (bench/prep.py), to recognise its PHINC test sentences."""
    s = s.lower()
    s = re.sub(r"https?://\S+|@\w+|#\w+|&\w+;", " ", s)
    return " ".join(re.findall(r"[a-z]+(?:'[a-z]+)?", s))


# ---------------------------------------------------------------------------------------------------------------
# readers: each yields sentences as word lists

def read_phinc(data: Path, test_sentences: set[str]):
    skipped = 0
    with open(data / "hin" / "PHINC.csv", encoding="utf-8", errors="replace") as f:
        for row in csv.DictReader(f):
            s = row.get("Sentence") or ""
            if prep_clean(s) in test_sentences:
                skipped += 1
                continue
            yield clean(s)
    print("  PHINC: left out", skipped, "benchmark test sentences")


def read_cmu(data: Path, splits=("train", "validation")):
    import pyarrow.parquet as pq
    for split in splits:
        for r in pq.read_table(data / "hin" / f"cmu_dog_{split}.parquet", columns=["translation"]).to_pylist():
            yield clean(r["translation"]["hi_en"] or "")


def read_hinge(data: Path):
    import ast
    with open(data / "hin" / "HinGE.csv", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            try:
                for s in ast.literal_eval(row["Human-generated Hinglish"]):
                    yield clean(s)
            except (ValueError, SyntaxError):
                continue


def read_top(data: Path, human_only=False):
    base = data / "hin" / "top" / "Hinglish-TOP-Dataset-main" / "Dataset"
    files = list((base / "Human Annotated Data").glob("*.tsv"))
    if not human_only:
        files += list((base / "Synthetically Generated Data").glob("*.tsv"))
    for p in files:
        with open(p, encoding="utf-8") as f:
            next(f)
            for line in f:
                t = line.split("\t")
                if len(t) > 1:
                    yield clean(t[1])


def dakshina(data: Path):
    return data / "dakshina" / "dakshina_dataset_v1.0" / "hi"


def read_dak_sent(data: Path):
    with open(dakshina(data) / "romanized" / "hi.romanized.rejoined.tsv", encoding="utf-8") as f:
        for line in f:
            t = line.rstrip("\n").split("\t")
            if len(t) > 1:
                yield clean(t[1])


def read_everyday(data: Path):
    with open(data / "hin" / "everyday_conversations.csv", encoding="utf-8") as f:
        r = csv.reader(f)
        next(r)
        for row in r:
            for s in row:
                yield clean(s)


def dak_romanisations(data: Path):
    """native word -> Counter(roman spelling -> how many annotators/uses), from the lexicons and the aligned sentences."""
    rom = collections.defaultdict(collections.Counter)
    for split in ("train", "dev", "test"):
        with open(dakshina(data) / "lexicons" / f"hi.translit.sampled.{split}.tsv", encoding="utf-8") as f:
            for line in f:
                t = line.rstrip("\n").split("\t")
                if len(t) == 3 and ASCII_WORD.fullmatch(t[1].lower()):
                    rom[t[0]][t[1].lower()] += int(t[2])
    with open(dakshina(data) / "romanized" / "hi.romanized.rejoined.aligned.cased_nopunct.tsv", encoding="utf-8") as f:
        for line in f:
            t = line.rstrip("\n").split("\t")
            if len(t) == 2 and ASCII_WORD.fullmatch(t[1].lower()):
                rom[t[0]][t[1].lower()] += 1
    return rom


def dak_wiki_counts(data: Path, rom, max_lines=1_000_000):
    """Hindi Wikipedia (Devanagari) word counts, spread over the romanisations people wrote for each word."""
    native = collections.Counter()
    p = dakshina(data) / "native_script_wikipedia" / "hi.wiki-filt.train.text.shuf.txt.gz"
    with gzip.open(p, "rt", encoding="utf-8") as f:
        for i, line in enumerate(f):
            if i >= max_lines:
                break
            native.update(w.strip("।,.!?;:\"'()[]{}-–—") for w in line.split())
    counts = collections.Counter()
    covered = 0
    for n, c in native.items():
        r = rom.get(n)
        if not r:
            continue
        covered += c
        tot = sum(r.values())
        for spelling, k in r.items():
            counts[spelling] += c * k / tot
    print(f"  Dakshina wiki: {sum(native.values())} words, {100 * covered / max(1, sum(native.values())):.0f}% spelled out")
    return counts


def core_words() -> set[str]:
    """the hand list (hinglish_core.txt)"""
    out = set()
    for line in open(HERE / "hinglish_core.txt", encoding="utf-8"):
        w = line.split("#", 1)[0].strip().lower()
        if w:
            out.add(w)
    return out


# ---------------------------------------------------------------------------------------------------------------
# spelling rules: only lower the bar for spellings that are also attested

VOWELS = set("aeiou")
SWAPS = [("aa", "a"), ("ee", "i"), ("oo", "u"), ("w", "v"), ("v", "w"), ("z", "j"), ("ph", "f"), ("f", "ph"),
         ("kh", "k"), ("sh", "s"), ("chh", "ch"), ("q", "k"), ("ai", "e"), ("e", "ai"), ("ou", "o"), ("au", "o")]


def variants(w: str):
    out = set()
    if len(w) >= 3:
        out.add(w[0] + "".join(c for c in w[1:] if c not in VOWELS))  # nahi -> nhi, bahut -> bht
        for i in range(1, len(w) - 1):
            if w[i] in VOWELS:
                out.add(w[:i] + w[i + 1:])  # karte -> krte
    for a, b in SWAPS:
        if a in w:
            out.add(w.replace(a, b))
    if w.endswith("n"):
        out.add(w[:-1])  # nahin -> nahi, kyun -> kyu
    else:
        out.add(w + "n")
    if w.endswith("a"):
        out.add(w + "a")  # kya -> kyaa
    if w.endswith("aa"):
        out.add(w[:-1])
    out.discard(w)
    return {v for v in out if v}


# ---------------------------------------------------------------------------------------------------------------

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, type=Path)
    ap.add_argument("--bench-test", type=Path, help="the benchmark's hi_test.txt (its sentences are left out)")
    ap.add_argument("--english", choices=["top", "all", "none"], default="top")
    ap.add_argument("--english-top", type=int, default=4000)
    ap.add_argument("--out-dict", type=Path, default=common.ASSETS / "main_hi-Latn.dict")
    ap.add_argument("--no-compile", action="store_true")
    args = ap.parse_args()
    data = args.data

    test = set()
    if args.bench_test and args.bench_test.exists():
        test = {s.strip() for s in args.bench_test.read_text(encoding="utf-8").split("\n") if s.strip()}

    print("reading corpora")
    readers = {
        "cmu": lambda: read_cmu(data),
        "phinc": lambda: read_phinc(data, test),
        "hinge": lambda: read_hinge(data),
        "top": lambda: read_top(data),
        "dak_sent": lambda: read_dak_sent(data),
        "everyday": lambda: read_everyday(data),
    }
    uni = {k: collections.Counter() for k in WEIGHTS}
    bi = {k: collections.Counter() for k in WEIGHTS}
    for name, rd in readers.items():
        n = 0
        for ws in rd():
            if not ws:
                continue
            n += 1
            uni[name].update(ws)
            bi[name].update(zip(ws, ws[1:]))
        print(f"  {name}: {n} sentences, {sum(uni[name].values())} words, {len(uni[name])} distinct")
    rom = dak_romanisations(data)
    uni["dak_wiki"] = dak_wiki_counts(data, rom)
    dak_spellings = collections.Counter()
    for r in rom.values():
        dak_spellings.update(r)
    totals = {k: max(1.0, sum(v.values())) for k, v in uni.items()}

    def prob(w):
        return sum(WEIGHTS[k] * uni[k].get(w, 0) / totals[k] for k in WEIGHTS)

    # ---- English words (the English dictionary has them) -----------------------------------------------------
    _, en = common.read_combined(common.WORDLISTS / "main_en_US.combined.gz")
    en_plain = {w for w in en if w == w.lower()}
    # names: written capitalised in English ("Delhi", "Google") or in the names add-on ("Zomato"); those lists
    # give them their capitals, so the lower-case chat spelling stays out of here
    proper = {w.lower() for w in en if w != w.lower()} - en_plain
    names_path = common.WORDLISTS / "names_en.combined.gz"
    if names_path.exists():
        proper |= {w.lower() for w in common.read_combined(names_path)[1]}
    hindi = set(dak_spellings)  # spellings annotators wrote for Hindi words
    core = core_words()

    # ---- admission ---------------------------------------------------------------------------------------------
    human = collections.Counter()
    sources = collections.Counter()
    for k in HUMAN:
        human.update(uni[k])
        sources.update(uni[k].keys())
    every = collections.Counter()
    for k in WEIGHTS:
        every.update({w: 1 for w in uni[k]})
    vocab = set()
    for w, c in human.items():
        if c >= 2 or sources[w] >= 2:
            vocab.add(w)
    # Dakshina romanisations of Hindi words that Wikipedia uses at least a little
    for w, c in uni["dak_wiki"].items():
        if c >= 3 and w in dak_spellings:
            vocab.add(w)
    # spelling variants of common words, if anyone wrote them
    common_words = [w for w in vocab if human[w] >= 5]
    by_rule = 0
    for w in common_words:
        for v in variants(w):
            if v not in vocab and every.get(v):
                vocab.add(v)
                by_rule += 1
    core_missing = []
    for line in open(HERE / "hinglish_core.txt", encoding="utf-8"):
        w = line.split("#", 1)[0].strip().lower()
        if not w:
            continue
        if every.get(w) or w in dak_spellings:
            vocab.add(w)
        else:
            core_missing.append(w)
    # one-letter chat words (h = hai, m = main, r = are, n = and, v = bhi/we, y = why, k = ok/kya); other single
    # letters in tweets are mostly smileys (":p", ":d") and stay out
    vocab = {w for w in vocab if len(w) >= 2 or w in SINGLE_LETTERS}
    print(f"vocabulary {len(vocab)} (+{by_rule} spelling variants); hand-list words never attested: {core_missing}")

    names = {w for w in vocab if w in proper and w not in hindi and w not in core}
    vocab -= names
    print(f"names left to the English and names lists: {len(names)}")
    # English policy
    eng = {w for w in vocab if w in en_plain and w not in hindi}
    if args.english == "none":
        keep_eng = set()
    elif args.english == "all":
        keep_eng = eng
    else:
        keep_eng = set(sorted(eng, key=lambda w: (-human[w], w))[:args.english_top])
    vocab = (vocab - eng) | keep_eng
    print(f"English words in code-mixed text: {len(eng)}, kept: {len(keep_eng)}; vocabulary now {len(vocab)}")

    # ---- values ------------------------------------------------------------------------------------------------
    entries = {}
    for w in vocab:
        f = common.to_f(prob(w))
        if w in core:
            f = max(f, 60)
        entries[w] = common.Entry(w, f, common.looks_offensive(w))

    # ---- bigrams -------------------------------------------------------------------------------------------------
    pair_w = collections.defaultdict(float)
    pair_raw = collections.Counter()
    for k in WEIGHTS:
        if not bi[k]:
            continue
        for (a, b), c in bi[k].items():
            if a in entries and b in entries:
                pair_w[(a, b)] += WEIGHTS[k] * c / totals[k]
                pair_raw[(a, b)] += c
    nexts = collections.defaultdict(list)
    for (a, b), pw in pair_w.items():
        if pair_raw[(a, b)] < 3:
            continue
        pa = sum(WEIGHTS[k] * uni[k].get(a, 0) / totals[k] for k in WEIGHTS if bi[k])
        if pa <= 0:
            continue
        fb = common.to_f(pw / pa, hi=255)
        if fb >= entries[b].f + 6:
            nexts[a].append((fb, b))
    nb = 0
    for a, lst in nexts.items():
        entries[a].bigrams = [(b, fb) for fb, b in sorted(lst, reverse=True)[:BIGRAMS_PER_WORD]]
        nb += len(entries[a].bigrams)
    print("bigrams", nb)

    for w in ("yaar", "haan", "acha", "accha", "nahi", "nhi", "nahin", "kya", "kyaa", "hai", "h", "bahut", "bht",
              "bohot", "bhai", "zyada", "plz", "rhe", "krte", "gye", "apko", "yr", "aj", "pta", "movie", "the", "is"):
        e = entries.get(w)
        print(f"  {w}={e.f if e else '-'}", end="")
    print()

    # English typos from tweets ("teh", "freind") would stop English autocorrect when both languages are on
    import misspellings
    dropped = misspellings.drop_misspellings(entries, en, hindi | core, core)
    print(f"English misspellings left out: {len(dropped)}")

    out = common.WORDLISTS / "main_hi_Latn.combined.gz"
    header = common.header_line("main", "hi_ZZ", "Hinglish for Myna", 30)
    n = common.write_combined(out, header, entries.values())
    print("wrote", out, n, "words")
    if not args.no_compile:
        size = common.compile_dict(out, args.out_dict, data / "heli" / "dicttool_aosp.jar")
        print("compiled", args.out_dict.name, size, "bytes")


if __name__ == "__main__":
    main()
