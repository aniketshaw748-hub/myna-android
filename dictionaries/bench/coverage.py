"""How many real Hinglish words each dictionary set knows (token coverage), today's vs the rebuilt ones.

Texts: the held-out benchmark sets (PHINC test split, CMU Hinglish DoG test split) and, if given, hinglishNorm
(Makhija et al. 2020, chat messages with a language tag per word). hinglishNorm and L3Cube's HingCorpus are
licensed for non-commercial use only: they are read here to measure, never used to build anything Myna ships.

Usage: python coverage.py <old dict dir> <new dict dir> --bench <bench folder> [--norm hinglishNorm.json] [--out f.md]
"""
import ast
import collections
import json
import re
import sys
from pathlib import Path

args = sys.argv[1:]


def opt(name, default=None):
    return args[args.index(name) + 1] if name in args else default


sys.path.insert(0, opt("--bench"))
import dictparse  # noqa: E402

WORD = re.compile(r"[a-z]+(?:'[a-z]+)?")


def words(path):
    _, _, uni, _ = dictparse.read_dict(str(path))
    return {w.lower() for w in uni}


def main():
    old, new = Path(args[0]), Path(args[1])
    bench = Path(opt("--bench"))
    d = {}
    for tag, folder in (("today", old), ("new", new)):
        en = words(folder / "main_en-US.dict")
        hi = words(folder / "main_hi-Latn.dict")
        names = words(folder / "names_en.dict") if (folder / "names_en.dict").exists() else set()
        d[tag] = {"hi": hi, "all": en | hi | names}
    texts = {}
    for name, p in (("PHINC test split", bench / "data" / "hi_test.txt"),
                    ("CMU Hinglish DoG test split", bench / "data" / "hi_chat_test.txt")):
        if p.exists():
            texts[name] = (WORD.findall(p.read_text(encoding="utf-8").lower()), None)
    if opt("--norm"):
        toks, hindi = [], []
        for r in json.load(open(opt("--norm"), encoding="utf-8")):
            ws = r["inputText"].lower().split()
            try:
                tags = ast.literal_eval(r["tags"])
            except (ValueError, SyntaxError):
                continue
            if len(tags) != len(ws):
                continue
            for w, t in zip(ws, tags):
                if WORD.fullmatch(w):
                    toks.append(w)
                    if t == "Hindi":
                        hindi.append(w)
        texts["hinglishNorm chat (all words)"] = (toks, None)
        texts["hinglishNorm chat (words tagged Hindi)"] = (hindi, "hi")
    lines = ["| text | words | known, today (en+hi) | known, new (en+hi+names) | Hindi-tagged known by the Hinglish list alone, today | ... new |",
             "|---|---|---|---|---|---|"]
    for name, (toks, kind) in texts.items():
        n = len(toks)
        a = [100 * sum(t in d[tag]["all"] for t in toks) / n for tag in ("today", "new")]
        if kind == "hi":
            h = [100 * sum(t in d[tag]["hi"] for t in toks) / n for tag in ("today", "new")]
            hs = f"{h[0]:.1f}% | {h[1]:.1f}%"
        else:
            hs = "- | -"
        lines.append(f"| {name} | {n} | {a[0]:.1f}% | {a[1]:.1f}% | {hs} |")
        miss = collections.Counter(t for t in toks if t not in d["new"]["all"])
        print(name, "most common unknown in new:", miss.most_common(25))
    out = "\n".join(lines) + "\n"
    print(out)
    if opt("--out"):
        Path(opt("--out")).write_text(out, encoding="utf-8")


if __name__ == "__main__":
    main()
