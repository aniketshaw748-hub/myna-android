# SPDX-License-Identifier: GPL-3.0-only
"""Takes common English misspellings out of the Hinglish word list.

Tweets and chat (the Hinglish sources) are full of English typos ("teh", "recieve", "freind"); as words of the
Hinglish list they stop the keyboard from correcting them when English and Hinglish are on together. A word of
the Hinglish list is dropped when it is not a known Hindi spelling and either
  - Wikipedia lists it as a common English misspelling (en_misspellings.txt), or
  - it is 3+ letters and one edit (a letter dropped, added, changed, or two letters swapped) from one of the
    5,000 most common English words, which is at least 20 times as common (35 points on the 0..255 scale).
Known Hindi spellings are kept: the romanisations Dakshina's annotators wrote, the hand list (hinglish_core.txt),
chat spellings of common Hindi words (a vowel changed, added or dropped: "kre", "ker", "phr"), and real English
words. One exception: two letters of one of the 1,000 most common English words swapped ("teh", "hte") is a typo
even if an annotator once wrote a rare Hindi word that way; only the hand list overrides that.

build_hi.py calls drop_misspellings(); to apply it to the committed word list only:
    python misspellings.py --data <folder fetch.py filled (needs dakshina/ and heli/dicttool_aosp.jar)>
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import common  # noqa: E402

HERE = Path(__file__).parent
LETTERS = "abcdefghijklmnopqrstuvwxyz'"
TOP_ENGLISH = 5000
RATIO_POINTS = 35  # 8 points = twice as common; 35 = about 20 times
TOP_SWAPPED = 1000  # "two letters swapped" is checked against the 1,000 most common English words
HINDI_VARIANT_BASE_F = 120  # Hindi words this common protect their chat spellings
# Reviewed by hand among the words the rules above flagged: Hinglish, Urdu and Punjabi chat spellings and chat
# words that only look like English typos. Always kept.
KEEP = {
    "boht",   # bahut
    "vich",   # Punjabi: in
    "mohe",   # me (poetic, songs)
    "hadh",   # hadd: limit
    "aks",    # reflection
    "arj", "arz",  # arz: request
    "deda",   # Punjabi: gives
    "fakr",   # fakhr: pride
    "farj",   # farz: duty
    "phas",   # phas gaya: got stuck
    "phad",   # phaad: tear
    "prr",    # par
    "roda",   # Punjabi: stone
    "nak",    # naak: nose
    "hann",   # Punjabi: yes
    "bigg",   # Bigg Boss
    "ohh", "umm", "uhh", "ofc", "thanx",  # chat words typed on purpose
}
VOWELS = "aeiou"


def wikipedia_misspellings() -> set[str]:
    out = set()
    for line in open(HERE / "en_misspellings.txt", encoding="utf-8"):
        if "->" in line and not line.startswith("#"):
            out.add(line.split("->", 1)[0].strip().lower())
    return out


def one_edit(w: str) -> set[str]:
    out = set()
    for i in range(len(w) + 1):
        a, b = w[:i], w[i:]
        if b:
            out.add(a + b[1:])
            out.update(a + c + b[1:] for c in LETTERS)
        if len(b) > 1:
            out.add(a + b[1] + b[0] + b[2:])
        out.update(a + c + b for c in LETTERS)
    out.discard(w)
    return out


def swaps(w: str) -> set[str]:
    return {w[:i] + w[i + 1] + w[i] + w[i + 2:] for i in range(len(w) - 1) if w[i] != w[i + 1]}


def vowel_edits(w: str) -> set[str]:
    out = set()
    for i in range(len(w) + 1):
        a, b = w[:i], w[i:]
        if b and b[0] in VOWELS:
            out.add(a + b[1:])
            out.update(a + v + b[1:] for v in VOWELS)
        out.update(a + v + b for v in VOWELS)
    out.discard(w)
    return out


def drop_misspellings(entries: dict[str, common.Entry], english: dict[str, common.Entry],
                      hindi: set[str], core: set[str]) -> list[tuple[str, str]]:
    """Removes misspellings from entries (and next-word pairs pointing at them); returns (word, reason) dropped."""
    en_f: dict[str, int] = {}
    for w, e in english.items():
        en_f[w.lower()] = max(en_f.get(w.lower(), 0), e.f)
    ranked = sorted(en_f.items(), key=lambda kv: -kv[1])
    top = dict(ranked[:TOP_ENGLISH])
    very_top = dict(ranked[:TOP_SWAPPED])
    wiki = wikipedia_misspellings()
    keep = set(hindi) | set(en_f)
    # chat spellings of common Hindi words are Hindi too: a vowel changed, added or dropped ("kre" for "kare",
    # "ker" for "kar", "phr" for "phir"), or one of build_hi's spelling rules
    import build_hi
    for w in [w for w in hindi if w in entries and entries[w].f >= HINDI_VARIANT_BASE_F]:
        keep |= vowel_edits(w) | build_hi.variants(w)
    dropped = []
    for w, e in list(entries.items()):
        if w in core or w in KEEP:
            continue
        # two letters of a very common English word swapped ("teh", "hte", "adn") is a typo even when some
        # annotator once wrote a rare Hindi word that way
        swapped = []
        if len(w) >= 3 and w not in en_f:
            swapped = [v for v in swaps(w) if v in very_top and very_top[v] - e.f >= RATIO_POINTS]
        if swapped:
            dropped.append((w, max(swapped, key=very_top.get)))
        elif w in keep:
            continue
        elif w in wiki:
            dropped.append((w, "listed"))
        elif len(w) >= 3:
            near = [v for v in one_edit(w) if v in top and top[v] - e.f >= RATIO_POINTS]
            if near:
                dropped.append((w, max(near, key=top.get)))
    gone = {w for w, _ in dropped}
    for w in gone:
        del entries[w]
    for e in entries.values():
        if e.bigrams:
            e.bigrams = [(b, f) for b, f in e.bigrams if b not in gone]
    return dropped


def dakshina_spellings(data: Path) -> set[str]:
    import build_hi
    return {s for r in build_hi.dak_romanisations(data).values() for s in r}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, type=Path)
    args = ap.parse_args()
    import build_hi
    path = common.WORDLISTS / "main_hi_Latn.combined.gz"
    header, entries = common.read_combined(path)
    _, english = common.read_combined(common.WORDLISTS / "main_en_US.combined.gz")
    core = build_hi.core_words()
    hindi = dakshina_spellings(args.data) | core
    before = len(entries)
    dropped = drop_misspellings(entries, english, hindi, core)
    print(f"dropped {len(dropped)} of {before}")
    for w, r in sorted(dropped):
        print(f"  {w}\t{r}")
    common.write_combined(path, header, entries.values())
    size = common.compile_dict(path, common.ASSETS / "main_hi-Latn.dict", args.data / "heli" / "dicttool_aosp.jar")
    print("compiled main_hi-Latn.dict", size, "bytes")


if __name__ == "__main__":
    main()
