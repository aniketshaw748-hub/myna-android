# SPDX-License-Identifier: GPL-3.0-only
"""Shared pieces of Myna's dictionary build: tokenising, the probability -> 0..255 scale, reading and
writing HeliBoard/AOSP ".combined" word lists, and compiling them with dicttool_aosp.jar.

The binary format the app reads (v2, "format 202") stores, per word, a 0..255 value where 8 points mean
"twice as likely" (jni/src/dictionary/utils/probability_utils.h), and per word a list of next words
(bigrams) quantised to 16 steps between the next word's own value and 255. It has no room for 3-grams.
"""
from __future__ import annotations

import gzip
import hashlib
import math
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent          # dictionaries/
WORDLISTS = ROOT / "wordlists"
ASSETS = ROOT.parent / "app" / "src" / "main" / "assets" / "dicts"

# a word: letters (any Latin letter, accents included), with inner apostrophes ("don't", "o'clock")
WORD_RE = re.compile(r"[^\W\d_]+(?:'[^\W\d_]+)*")
APOS = str.maketrans({"’": "'", "‘": "'", "`": "'"})

# The scale. f = SCALE_A + 8 * log2(p), p = the word's share of running words. SCALE_A was fitted so that the
# new English list keeps the old list's overall level (same mean value over the 50,000 most frequent words),
# which keeps HeliBoard's autocorrect thresholds meaning what they meant. Hinglish and the names add-on use the
# same scale, so English, Hinglish and names compete fairly when two languages are on.
SCALE_A = 248.3


def to_f(p: float, lo: int = 1, hi: int = 254) -> int:
    if p <= 0:
        return lo
    return max(lo, min(hi, int(round(SCALE_A + 8 * math.log2(p)))))


def tokens(text: str):
    """Words in a line of text, apostrophes normalised. Case is kept."""
    return WORD_RE.findall(text.translate(APOS))


def is_latin_word(w: str) -> bool:
    return all(("a" <= c.lower() <= "z") or c == "'" or (c.isalpha() and ord(c) < 0x250) for c in w)


# ---------------------------------------------------------------------------------------------------------------
# .combined files

class Entry:
    __slots__ = ("word", "f", "offensive", "not_a_word", "shortcuts", "bigrams")

    def __init__(self, word, f, offensive=False, not_a_word=False):
        self.word = word
        self.f = f
        self.offensive = offensive
        self.not_a_word = not_a_word
        self.shortcuts = []   # (target, "whitelist" or int)
        self.bigrams = []     # (next word, f)


def read_combined(path) -> tuple[str, dict[str, Entry]]:
    opener = gzip.open if str(path).endswith(".gz") else open
    entries: dict[str, Entry] = {}
    header = ""
    cur = None
    with opener(path, "rt", encoding="utf-8") as fh:
        for line in fh:
            line = line.rstrip("\n")
            if not line.strip():
                continue
            if not line.startswith(" "):
                header = line
                continue
            s = line.strip()
            kv = dict(p.split("=", 1) for p in _split_attrs(s))
            if line.startswith("  "):
                if cur is None:
                    continue
                if "bigram" in kv:
                    cur.bigrams.append((kv["bigram"], int(kv.get("f", "0") or 0)))
                elif "shortcut" in kv:
                    f = kv.get("f", "0")
                    cur.shortcuts.append((kv["shortcut"], f if f == "whitelist" else int(f)))
                continue
            f = kv.get("f", "0")
            cur = Entry(kv["word"], 15 if f == "whitelist" else int(f),
                        kv.get("possibly_offensive") == "true" or "offensive" in kv.get("flags", ""),
                        kv.get("not_a_word") == "true")
            entries[cur.word] = cur
    return header, entries


def _split_attrs(s):
    # word values never contain commas in these lists; attributes are comma separated key=value
    return [p for p in s.split(",") if "=" in p]


def header_line(dict_type: str, locale: str, description: str, version: int) -> str:
    return (f"dictionary={dict_type}:{locale.lower()},locale={locale},description={description},"
            f"date={int(time.time())},version={version}")


# Words never written to any list, whatever the sources say: names of private people and small businesses that
# came in from the corpora. Kept as hashes (first 16 hex digits of the SHA-256 of the lower-case word) so the
# names themselves are not published here.
LEFT_OUT = {"c1890f800f81d6f0", "579be61436853d71"}


def left_out(w: str) -> bool:
    return hashlib.sha256(w.lower().encode("utf-8")).hexdigest()[:16] in LEFT_OUT


def write_combined(path, header: str, entries) -> int:
    """Writes entries (iterable of Entry, any order) sorted by value, as HeliBoard's own lists are. gz if path ends .gz.
    Words in LEFT_OUT are dropped, and so are next-word pairs that lead to them."""
    entries = sorted((e for e in entries if not left_out(e.word)), key=lambda e: (-e.f, e.word))
    opener = gzip.open if str(path).endswith(".gz") else open
    n = 0
    with opener(path, "wt", encoding="utf-8", newline="\n") as fh:
        fh.write(header + "\n")
        for e in entries:
            if "," in e.word or "=" in e.word:
                continue
            attrs = [f"word={e.word}", f"f={e.f}"]
            if e.offensive:
                attrs.append("possibly_offensive=true")
            if e.not_a_word:
                attrs.append("not_a_word=true")
            fh.write(" " + ",".join(attrs) + "\n")
            for t, f in e.shortcuts:
                fh.write(f"  shortcut={t},f={f}\n")
            for b, f in e.bigrams:
                if not left_out(b):
                    fh.write(f"  bigram={b},f={f}\n")
            n += 1
    return n


def compile_dict(combined_path, dict_path, jar=None):
    """Runs dicttool_aosp.jar makedict (v2 binary, the format HeliBoard ships). jar: path or $DICTTOOL_JAR."""
    jar = jar or os.environ.get("DICTTOOL_JAR")
    if not jar or not Path(jar).is_file():
        raise SystemExit("dicttool_aosp.jar not found: run fetch.py, or set DICTTOOL_JAR")
    src = Path(combined_path)
    tmp = None
    if src.suffix == ".gz":
        fd, tmp = tempfile.mkstemp(suffix=".combined")
        os.close(fd)
        with gzip.open(src, "rb") as a, open(tmp, "wb") as b:
            b.write(a.read())
        src = Path(tmp)
    # Compile into a temporary file beside the destination, check it, then replace the old asset in one step: a
    # failed or cut-short run leaves the working dictionary as it was.
    out = Path(dict_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    fd, staged = tempfile.mkstemp(prefix=out.name + ".", suffix=".tmp", dir=out.parent)
    os.close(fd)
    staged = Path(staged)
    staged.unlink()  # makedict writes the file itself
    try:
        r = subprocess.run(["java", "-Xmx3g", "-jar", str(jar), "makedict", "-s", str(src), "-d", str(staged)],
                           capture_output=True, text=True)
        if r.returncode != 0 or not staged.exists():
            raise SystemExit("makedict failed:\n" + r.stdout[-2000:] + r.stderr[-2000:])
        with open(staged, "rb") as fh:
            head = fh.read(4)
        if head != DICT_MAGIC or staged.stat().st_size < 64:
            raise SystemExit(f"makedict wrote no valid dictionary (header {head.hex()}); {out} is unchanged")
        os.replace(staged, out)
    finally:
        if staged.exists():
            staged.unlink()
        if tmp:
            os.unlink(tmp)
    return out.stat().st_size


# The first bytes of a binary dictionary (HeliBoard's FormatSpec.MAGIC_NUMBER), as in every shipped asset.
DICT_MAGIC = bytes.fromhex("9bc13afe")


# ---------------------------------------------------------------------------------------------------------------
# rude words: a word built on one of these stems is marked possibly_offensive (hidden when the user blocks
# offensive words), the same flag HeliBoard's lists use.
# Kept to clearly vulgar stems: everyday words that merely sound rude in one language ("chod/chhod" = leave,
# "saala" = brother-in-law) must stay suggestible.
OFFENSIVE_STEMS = (
    "fuck", "shit", "bitch", "cunt", "pussy", "whore", "slut", "nigg", "faggot", "retard", "bastard",
    "asshole", "motherf", "wank", "twat", "porn", "chutiya", "chutiye", "chutia", "chutiy", "bhosd", "bhosad",
    "madarch", "behench", "bhench", "benchod", "bhenchod", "behenchod", "gaand", "gandu", "lund", "randi",
    "harami", "haraami", "jhaant", "lauda", "lavda", "lawda", "lodu", "bsdk", "chodu", "chodna", "chudai",
)
_OFF_EXACT = {"mc", "bc", "bsdk", "mkc", "bkl", "loda", "lode", "lavde", "laude", "chut", "gand"}


def looks_offensive(w: str) -> bool:
    lw = w.lower()
    if lw in _OFF_EXACT:
        return True
    return any(s in lw for s in OFFENSIVE_STEMS)
