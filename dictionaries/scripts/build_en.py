# SPDX-License-Identifier: GPL-3.0-only
"""Builds Myna's English main dictionaries: wordlists/main_en_US.combined.gz -> assets/dicts/main_en-US.dict, and
with --region GB the British-spelling one (main_en_GB -> main_en-GB.dict, which Indian English phones use)

Words: HeliBoard's current en_US (or en_GB) list (AOSP, kept whole: it is hand-curated) + the words of its newer
"experimental" en_US list (built from Leipzig corpora, CC BY 4.0) that real text attests + very frequent words of
real text missing from both (e.g. "ok", "covid") + a short hand list of chat words (en_chat_words.txt).
Frequencies: how often each word is really used, half from news/web text (Leipzig eng_news_2024_1M and
eng_newscrawl-public_2018_1M, CC BY 4.0) and half from film/TV subtitles, which read like chat (HermitDave
FrequencyWords en 2018 from OpenSubtitles, CC BY-SA 4.0). Next-word pairs (bigrams): Leipzig's left-neighbour
co-occurrence counts, plus every pair already in the AOSP list.

    python build_en.py --data <folder fetch.py filled> [--fit]
"""
from __future__ import annotations

import argparse
import collections
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import common  # noqa: E402

LEIPZIG = ["eng_news_2024_1M", "eng_newscrawl-public_2018_1M"]
W_NEWS, W_SUBS = 0.5, 0.5
BIGRAMS_PER_WORD = 12


def load_leipzig(data: Path):
    """surface -> count, and (surface1, surface2) -> count over both corpora; total word tokens."""
    words = collections.Counter()
    pairs = collections.Counter()
    total = 0
    for name in LEIPZIG:
        d = data / "leipzig" / name
        id2w = {}
        for line in open(d / f"{name}-words.txt", encoding="utf-8"):
            t = line.rstrip("\n").split("\t")
            if len(t) < 3:
                continue
            w = t[1].translate(common.APOS)
            id2w[t[0]] = w
            if common.WORD_RE.fullmatch(w):
                c = int(t[2])
                words[w] += c
                total += c
        for line in open(d / f"{name}-co_n.txt", encoding="utf-8"):
            a, b, c, _ = line.split("\t")
            wa, wb = id2w.get(a), id2w.get(b)
            if wa and wb:
                pairs[(wa, wb)] += int(c)
    return words, pairs, total


def load_subs(data: Path):
    subs = collections.Counter()
    total = 0
    for line in open(data / "hermit" / "en_full.txt", encoding="utf-8"):
        w, c = line.split()
        w = w.translate(common.APOS)
        if common.WORD_RE.fullmatch(w):
            subs[w] += int(c)
            total += int(c)
    return subs, total


def us_to_gb(w: str):
    """British spellings an American spelling may have (center -> centre, organize -> organise, color -> colour)"""
    out = set()
    for a, b in (("ize", "ise"), ("yze", "yse"), ("ization", "isation"), ("izing", "ising"), ("ized", "ised"),
                 ("izes", "ises"), ("yzed", "ysed"), ("yzing", "ysing")):
        if w.endswith(a):
            out.add(w[: -len(a)] + b)
    for a, b in (("er", "re"), ("ers", "res"), ("or", "our"), ("ors", "ours"), ("og", "ogue"), ("ense", "ence")):
        if w.endswith(a) and len(w) > len(a) + 2:
            out.add(w[: -len(a)] + b)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, type=Path)
    ap.add_argument("--fit", action="store_true", help="print the scale constant that keeps the old level")
    ap.add_argument("--no-compile", action="store_true")
    ap.add_argument("--region", choices=["US", "GB"], default="US",
                    help="GB: British spelling base list (AOSP en_GB); Indian English phones (en-IN) get this one")
    args = ap.parse_args()
    data = args.data
    region = args.region

    _, old = common.read_combined(data / "heli" / f"main_en_{region}.combined")
    _, exp = common.read_combined(data / "heli" / f"main_en_{region}__experimental.combined")
    # next-word pairs of the AOSP list: only the US list has them; for GB they apply where both words exist
    _, aosp_pairs = (None, old) if region == "US" else common.read_combined(data / "heli" / "main_en_US.combined")
    news, news_pairs, news_total = load_leipzig(data)
    subs, subs_total = load_subs(data)
    print(f"old {len(old)} experimental {len(exp)} news tokens {news_total} subs tokens {subs_total}")

    # ---- vocabulary ----------------------------------------------------------------------------------------
    vocab: dict[str, common.Entry] = {}
    for w, e in old.items():
        vocab[w] = e
    news_by_key = collections.defaultdict(collections.Counter)
    for s, c in news.items():
        news_by_key[s.lower()][s] += c
    old_keys = {w.lower() for w in old}
    for w, e in exp.items():
        if w in vocab:
            vocab[w].offensive |= e.offensive
            continue
        lw = w.lower()
        # The experimental list is raw: it has "In"/"He" (sentence starts) next to "in"/"he", and one-off
        # hyphenated compounds. Take only new words, written the way real text mostly writes them.
        if lw in old_keys or len(w) < 2 or not common.WORD_RE.fullmatch(w):
            continue
        if region == "GB" and any(v in old_keys for v in us_to_gb(lw)):
            continue
        forms = news_by_key.get(lw)
        if forms and forms.most_common(1)[0][0] != w and forms[w] * 2 < sum(forms.values()):
            continue
        if news.get(w, 0) >= 5 or subs.get(lw, 0) >= 20:
            vocab[w] = common.Entry(w, 0, e.offensive or common.looks_offensive(w), e.not_a_word)
            vocab[w].shortcuts = e.shortcuts

    by_key = collections.defaultdict(list)
    for w in vocab:
        by_key[w.lower()].append(w)

    # words of real text missing from both lists
    added = []
    for k in sorted(set(news_by_key) | set(subs)):
        if k in by_key or not common.is_latin_word(k) or k.startswith("'") or k.endswith("'"):
            continue
        forms = news_by_key.get(k, collections.Counter())
        n_news = sum(forms.values())
        n_sub = subs.get(k, 0)
        lower_share = forms.get(k, 0) / n_news if n_news else 1.0
        if lower_share >= 0.3:
            ok = (n_news >= 30 and n_sub >= 30) or n_sub >= 1500 or n_news >= 300
            form = k
        else:  # mostly written capitalised: a name; only very common ones go in the main list
            form = forms.most_common(1)[0][0]
            ok = n_news >= 200 and not (form.isupper() and len(form) > 5)
        if ok and region == "GB" and any(v in by_key for v in us_to_gb(k)):
            continue  # "center", "organize": the British list has "centre", "organise"
        if ok and (len(form) >= 2 or form in ("a", "I")):
            vocab[form] = common.Entry(form, 0, common.looks_offensive(form))
            by_key[k].append(form)
            added.append(form)
    chat = []
    for line in open(Path(__file__).parent / "en_chat_words.txt", encoding="utf-8"):
        w = line.split("#", 1)[0].strip()
        if w and w not in vocab:
            vocab[w] = common.Entry(w, 0, common.looks_offensive(w))
            by_key[w.lower()].append(w)
            chat.append(w)
    print(f"vocabulary {len(vocab)}: +{len(vocab) - len(old) - len(added) - len(chat)} from experimental, "
          f"+{len(added)} from corpora, +{len(chat)} chat words")

    # ---- counts per entry ----------------------------------------------------------------------------------
    def home(surface: str):
        """the dictionary entry a corpus spelling counts for"""
        if surface in vocab:
            return surface
        cands = by_key.get(surface.lower())
        if not cands:
            return None
        low = surface.lower()
        return low if low in cands else max(cands, key=lambda w: news.get(w, 0))

    n_news = collections.Counter()
    for s, c in news.items():
        h = home(s)
        if h:
            n_news[h] += c
    n_subs = collections.Counter()
    for s, c in subs.items():
        cands = by_key.get(s)
        if not cands:
            continue
        # subtitles are all lower case: count for the spelling news text uses most ("i" -> "I", "india" -> "India")
        h = max(cands, key=lambda w: (news.get(w, 0), w == s))
        n_subs[h] += c

    def prob(w):
        return W_NEWS * n_news[w] / news_total + W_SUBS * n_subs[w] / subs_total

    if args.fit:
        top = sorted(old.values(), key=lambda e: -e.f)[:50000]
        diffs = [e.f - 8 * math.log2(prob(e.word)) for e in top if prob(e.word) > 0]
        print("fitted SCALE_A =", round(sum(diffs) / len(diffs), 2), "over", len(diffs), "words")
        return

    unseen = 0
    for w, e in vocab.items():
        p = prob(w)
        if p > 0:
            e.f = common.to_f(p)
        elif any(not c.isalpha() for c in w.replace("'", "")) and w in old:
            e.f = old[w].f  # "e-mail", "U.S.": spellings the tokenisers split; keep the curated value
        else:
            e.f = 1
            unseen += 1
        if w in chat and e.f < 90:
            e.f = 90  # chat words barely appear in news or subtitles; give them a mid value
    print("never seen in the corpora (kept at 1):", unseen)

    # ---- bigrams -------------------------------------------------------------------------------------------
    pair_counts = collections.Counter()
    for (a, b), c in news_pairs.items():
        ha, hb = home(a), home(b)
        if ha and hb:
            pair_counts[(ha, hb)] += c
    nexts = collections.defaultdict(list)
    for (a, b), c in pair_counts.items():
        if n_news[a] <= 0 or vocab[a].not_a_word or vocab[b].not_a_word:
            continue
        fb = common.to_f(c / n_news[a], hi=255)
        if fb >= vocab[b].f + 6:
            nexts[a].append((fb, b))
    n_old = n_new = 0
    for w, e in vocab.items():
        chosen = {}
        for fb, b in sorted(nexts.get(w, []), reverse=True)[:BIGRAMS_PER_WORD]:
            chosen[b] = fb
            n_new += 1
        if w in aosp_pairs:
            for b, _ in aosp_pairs[w].bigrams:
                if b in vocab and b not in chosen:
                    c = pair_counts.get((w, b), 0)
                    fb = common.to_f(c / n_news[w], hi=255) if c and n_news[w] else 0
                    chosen[b] = max(fb, vocab[b].f + 1)  # at least the small lift the old list gave
                    n_old += 1
        e.bigrams = sorted(((b, f) for b, f in chosen.items()), key=lambda t: -t[1])
    print(f"bigrams: {n_new} from Leipzig + {n_old} kept from AOSP")

    out = common.WORDLISTS / f"main_en_{region}.combined.gz"
    header = common.header_line("main", f"en_{region}", f"English ({'US' if region == 'US' else 'UK'}) for Myna", 60)
    n = common.write_combined(out, header, vocab.values())
    print("wrote", out, n, "words")
    if not args.no_compile:
        target = common.ASSETS / f"main_en-{region}.dict"
        size = common.compile_dict(out, target, data / "heli" / "dicttool_aosp.jar")
        print("compiled", target.name, size, "bytes")


if __name__ == "__main__":
    main()
