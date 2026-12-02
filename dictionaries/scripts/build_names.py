# SPDX-License-Identifier: GPL-3.0-only
"""Builds Myna's names add-on: popular companies, brands and apps (Wikidata, CC0) and places (GeoNames,
CC BY 4.0): countries, Indian states and districts, cities and towns of India, the world's bigger cities, and
the neighbourhoods and landmarks of Kolkata, Mumbai, Delhi and Bengaluru.
wordlists/names_en.combined.gz -> assets/dicts/names_en.dict  (type "names"; loaded next to the main dictionary
for English and Hinglish, see DictionaryFactory.getAvailableDictsForLocale).

Names are split into words ("Tata Motors" -> "Tata", "Motors"); a word already in the English or Hinglish
dictionary in any capitalisation is left to that dictionary, so a name never takes over an everyday word
("Apple", "Shell", "Bas"). Values sit in a middle band, 60..120 (common English words are 150-220), so a name
is offered and accepted as typed but rarely wins an autocorrect against a real word.

    python build_names.py --data <folder fetch.py filled> [--refresh-wikidata]
"""
from __future__ import annotations

import argparse
import collections
import json
import math
import sys
import time
import unicodedata
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import common  # noqa: E402

# Wikidata classes ("instance of") that hold companies, brands, apps and services people name in chat.
CLASSES = {
    "Q4830453": "business", "Q783794": "company", "Q891723": "public company", "Q6881511": "enterprise",
    "Q431289": "brand", "Q167037": "corporation", "Q18388277": "technology company", "Q1058914": "software company",
    "Q2401749": "telecommunications company", "Q1266169": "telephone company", "Q46970": "airline", "Q22687": "bank",
    "Q2111088": "private bank", "Q786820": "automobile manufacturer", "Q15081030": "motorcycle manufacturer",
    "Q507619": "retail chain", "Q35127": "website", "Q620615": "mobile app", "Q3220391": "social networking service",
    "Q1331793": "media company", "Q210167": "video game developer", "Q1137109": "video game publisher",
    "Q1589009": "privately held company", "Q5621421": "private company", "Q658255": "subsidiary",
    "Q740752": "transport company", "Q1762059": "film production company", "Q18127": "record label",
    "Q1194970": "dot-com company", "Q19967801": "online service", "Q1668024": "service on Internet",
    "Q4382945": "online shop", "Q1751429": "fast food restaurant", "Q2001305": "television channel",
    "Q15265344": "broadcaster", "Q11691": "stock exchange", "Q129238": "startup company", "Q4539": "cooperative",
    "Q3591545": "financial services company", "Q27973": "ridesharing company", "Q559856": "online video platform",
    "Q59152282": "video streaming service", "Q723685": "video on demand", "Q7397": "software",
}
WORLD_MIN_SITELINKS = 20      # a company or brand known around the world
INDIA_MIN_SITELINKS = 3       # Indian ones (country India, or headquarters in India): a much lower bar
SOFTWARE_MIN_SITELINKS = 60   # "software" is huge; only the famous (WhatsApp, Chrome, Android)
STOP = {"inc", "ltd", "limited", "company", "corporation", "corp", "group", "holdings", "ag", "sa", "plc", "llc",
        "gmbh", "co", "the", "and", "of", "pvt", "private", "se", "nv", "bv", "spa", "kg", "oy", "ab", "asa", "as"}
METROS = {  # centre (lat, lon), radius km
    "Kolkata": (22.5726, 88.3639, 30), "Mumbai": (19.0760, 72.8777, 40), "Delhi": (28.6139, 77.2090, 35),
    "Bengaluru": (12.9716, 77.5946, 30),
}
LANDMARK_CODES = {"MNMT", "TMPL", "MSQE", "CH", "PRK", "STDM", "MALL", "AIRP", "RSTN", "UNIV", "MUS", "PAL", "FT",
                  "ZOO", "HSTS", "GDN", "SQR", "BDG", "MKT", "LK", "RSTP", "MTRO"}
LOCALITY_CODES = {"PPLX", "PPL", "PPLL", "PPLA3", "PPLA4", "SCH"}


def sparql(query: str) -> list[dict]:
    url = "https://query.wikidata.org/sparql?" + urllib.parse.urlencode({"query": query, "format": "json"})
    req = urllib.request.Request(url, headers={"User-Agent": "myna-dictionary-build/1.0 (open-source keyboard)"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                return json.load(r)["results"]["bindings"]
        except Exception as e:  # timeouts and 429s: wait and retry
            print("   retry", attempt + 1, e)
            time.sleep(20 * (attempt + 1))
    raise SystemExit("Wikidata query failed: " + query[:200])


def wikidata(data: Path, refresh: bool) -> dict[str, tuple[int, bool]]:
    """label -> (sitelinks, Indian?)"""
    cache = data / "wikidata" / "companies.json"
    if cache.exists() and not refresh:
        return {k: tuple(v) for k, v in json.loads(cache.read_text(encoding="utf-8")).items()}
    out: dict[str, list] = {}

    def add(rows, indian):
        for r in rows:
            label = r["label"]["value"]
            sl = int(r["sl"]["value"])
            old = out.get(label, [0, False])
            out[label] = [max(old[0], sl), old[1] or indian]

    for q, name in CLASSES.items():
        floor = SOFTWARE_MIN_SITELINKS if q == "Q7397" else WORLD_MIN_SITELINKS
        rows = sparql(f"""SELECT DISTINCT ?label ?sl WHERE {{ ?item wdt:P31 wd:{q} ; wikibase:sitelinks ?sl .
            FILTER(?sl >= {floor}) ?item rdfs:label ?label FILTER(lang(?label) = "en") }}""")
        print(f"  {name}: {len(rows)}")
        add(rows, False)
        if q != "Q7397":
            rows = sparql(f"""SELECT DISTINCT ?label ?sl WHERE {{ ?item wdt:P31 wd:{q} ; wikibase:sitelinks ?sl .
                FILTER(?sl >= {INDIA_MIN_SITELINKS}) {{ ?item wdt:P17 wd:Q668 }} UNION {{ ?item wdt:P159/wdt:P17 wd:Q668 }}
                ?item rdfs:label ?label FILTER(lang(?label) = "en") }}""")
            print(f"  {name}, India: {len(rows)}")
            add(rows, True)
        time.sleep(2)
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_text(json.dumps(out, ensure_ascii=False, indent=0), encoding="utf-8")
    return {k: tuple(v) for k, v in out.items()}


def km(lat1, lon1, lat2, lon2):
    p = math.pi / 180
    a = 0.5 - math.cos((lat2 - lat1) * p) / 2 + math.cos(lat1 * p) * math.cos(lat2 * p) * (1 - math.cos((lon2 - lon1) * p)) / 2
    return 12742 * math.asin(math.sqrt(a))


def name_words(name: str):
    for w in common.tokens(name):
        if w.lower() in STOP or len(w) < 2:
            continue
        if not (w[0].isupper() or any(c.isupper() for c in w[1:])):  # "iPhone", "eBay" count; plain lower case does not
            continue
        if w.isupper() and len(w) > 5:
            continue
        yield w


def fold_ascii(w: str) -> str:
    """"Brasília" -> "Brasilia"; letters with no plain form ("Łódź", "Ørsted") stay non-ASCII"""
    return "".join(c for c in unicodedata.normalize("NFD", w) if not unicodedata.combining(c))


def attested_counts(data: Path) -> collections.Counter:
    """lower-case word counts of English text: Leipzig news (if fetched) + subtitles (HermitDave)"""
    seen = collections.Counter()
    for name in ("eng_news_2024_1M", "eng_newscrawl-public_2018_1M"):
        p = data / "leipzig" / name / f"{name}-words.txt"
        if p.exists():
            for line in open(p, encoding="utf-8"):
                t = line.rstrip("\n").split("\t")
                if len(t) == 3:
                    seen[t[1].lower()] += int(t[2])
    p = data / "hermit" / "en_full.txt"
    if p.exists():
        for line in open(p, encoding="utf-8"):
            w, c = line.split()
            seen[w] += int(c)
    return seen


def ascii_only(best: dict[str, int], seen: collections.Counter) -> tuple[dict[str, int], int, int]:
    """Only names spelled in plain letters: people type on an Indian Latin keyboard, and the keyboard matches
    accents loosely, so "Pātan" would answer "pata". A name with accents is replaced by its plain spelling
    ("Brasilia") only when English text writes it that way at least 20 times; otherwise it is left out."""
    out = {w: f for w, f in best.items() if w.isascii()}
    replaced = dropped = 0
    for w, f in best.items():
        if w.isascii():
            continue
        plain = fold_ascii(w)
        if plain.isascii() and seen.get(plain.lower(), 0) >= 20:
            if f > out.get(plain, 0):
                out[plain] = f
            replaced += 1
        else:
            dropped += 1
    return out, replaced, dropped


def too_risky(w: str, f: int, common_en: set[str]) -> bool:
    """A typo of a common word must not be a "valid word" just because some small place or code is spelled that
    way ("tp" for "to", "gree" for "free"): the keyboard keeps what was typed when it is a word. So short names,
    and names one wrong key away from a common English word, need to be famous to stay."""
    if len(w) <= 3:
        return f < 108
    if len(w) > 6 or f >= 105:
        return False
    lw = w.lower()
    for i, c in enumerate(lw):
        for r in "abcdefghijklmnopqrstuvwxyz":
            if r != c and lw[:i] + r + lw[i + 1:] in common_en:
                return True
    return False


def write_names(names: dict[str, int], args):
    out = common.WORDLISTS / "names_en.combined.gz"
    entries = [common.Entry(w, f, common.looks_offensive(w)) for w, f in names.items()]
    n = common.write_combined(out, common.header_line("names", "en", "Names of companies and places for Myna", 1), entries)
    print("wrote", out, n, "words")
    if not args.no_compile:
        size = common.compile_dict(out, common.ASSETS / "names_en.dict", args.data / "heli" / "dicttool_aosp.jar")
        print("compiled names_en.dict", size, "bytes")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, type=Path)
    ap.add_argument("--refresh-wikidata", action="store_true")
    ap.add_argument("--no-compile", action="store_true")
    ap.add_argument("--refilter", action="store_true",
                    help="only re-apply the plain-letters rule to the existing wordlists/names_en.combined.gz")
    args = ap.parse_args()
    if args.refilter:
        _, ents = common.read_combined(common.WORDLISTS / "names_en.combined.gz")
        _, en = common.read_combined(common.WORDLISTS / "main_en_US.combined.gz")
        en_keys = {w.lower() for w in en}
        kept, replaced, dropped = ascii_only({w: e.f for w, e in ents.items()}, attested_counts(args.data))
        common_en = {w.lower() for w, e in en.items() if e.f >= 140}
        kept = {w: f for w, f in kept.items()
                if w in ents or (w.lower() not in en_keys and not too_risky(w, f, common_en))}
        print(f"names {len(kept)}: {replaced} accented names now in plain letters, {dropped} left out")
        write_names(kept, args)
        return
    data = args.data
    geo = data / "geonames"

    best: dict[str, int] = {}

    def offer(word, f, why):
        f = max(60, min(120, int(round(f))))
        if f > best.get(word, 0):
            best[word] = f
            kinds[word] = why

    kinds: dict[str, str] = {}

    # ---- companies and brands ----------------------------------------------------------------------------------
    print("Wikidata")
    for label, (sl, indian) in wikidata(data, args.refresh_wikidata).items():
        f = 60 + 12 * math.log2(max(sl, 5) / 5) + (6 if indian else 0)
        for w in name_words(label):
            offer(w, f, "brand")

    # ---- places --------------------------------------------------------------------------------------------------
    for line in open(geo / "countryInfo.txt", encoding="utf-8"):
        if line.startswith("#"):
            continue
        t = line.split("\t")
        for w in name_words(t[4]):
            offer(w, 115, "country")
        for w in name_words(t[5]):  # capital
            offer(w, 105, "capital")
    for line in open(geo / "admin1CodesASCII.txt", encoding="utf-8"):
        code, name, ascii_name, _ = line.rstrip("\n").split("\t")
        if code.startswith("IN."):
            for w in name_words(ascii_name):
                offer(w, 112, "Indian state")
    in_cities = []
    for line in open(geo / "cities1000.txt", encoding="utf-8"):
        t = line.rstrip("\n").split("\t")
        name, ascii_name, cc, pop = t[1], t[2], t[8], int(t[14] or 0)
        indian = cc == "IN"
        if not indian and pop < 50000:
            continue
        # Indian places are written plainly ("Asansol", not GeoNames' "Āsansol"); others keep their accents ("Łódź")
        latin = common.is_latin_word(name.replace(" ", "").replace("-", "").replace("'", ""))
        nm = name if latin and not indian else ascii_name
        f = 60 + 15 * math.log10(max(pop, 1000) / 1000) + (6 if indian else 0)
        for w in name_words(nm):
            offer(w, f, "city")
        if indian and pop >= 500000:
            in_cities.append((t[3], f))
    # Indian districts, metro neighbourhoods and landmarks
    for line in open(geo / "IN.txt", encoding="utf-8"):
        t = line.rstrip("\n").split("\t")
        code, name, ascii_name = t[7], t[1], t[2]
        nm = ascii_name or name
        if code in ("ADM2", "ADM1"):
            for w in name_words(nm):
                offer(w, 95, "district")
            continue
        if code not in LOCALITY_CODES and code not in LANDMARK_CODES:
            continue
        lat, lon = float(t[4]), float(t[5])
        near = any(km(lat, lon, a, b) <= r for a, b, r in METROS.values())
        if code == "PPLX" or (near and code in LOCALITY_CODES):
            for w in name_words(nm):
                offer(w, 85 if near else 70, "locality")
        elif near:
            for w in name_words(nm):
                offer(w, 75, "landmark")
    # older and other spellings of the big Indian cities (Calcutta, Bombay, Bangalore), when English text uses them
    news = collections.Counter()
    for name in ("eng_news_2024_1M", "eng_newscrawl-public_2018_1M"):
        p = data / "leipzig" / name / f"{name}-words.txt"
        if p.exists():
            for line in open(p, encoding="utf-8"):
                t = line.rstrip("\n").split("\t")
                if len(t) == 3:
                    news[t[1]] += int(t[2])
    big = {}
    for line in open(geo / "cities1000.txt", encoding="utf-8"):
        t = line.rstrip("\n").split("\t")
        if t[8] == "IN" and int(t[14] or 0) >= 500000:
            for alt in t[3].split(","):
                if (news.get(alt, 0) >= 5 and common.WORD_RE.fullmatch(alt) and alt[0].isupper()
                        and not alt.isupper()):
                    big[alt] = max(big.get(alt, 0), 60 + 15 * math.log10(int(t[14]) / 1000) + 6)
    for w, f in big.items():
        offer(w, f, "city")

    best, replaced, dropped_accents = ascii_only(best, attested_counts(data))
    print(f"accented names: {replaced} now in plain letters, {dropped_accents} left out")
    for w in best:
        kinds.setdefault(w, "city")

    # ---- leave everyday words to the main dictionaries ---------------------------------------------------------
    # English words in any capitalisation, and Hindi words: spellings Dakshina's annotators wrote for Hindi words
    # and the hand list. (Build order en -> names -> hi: build_hi.py then leaves these names to this list, so
    # "YouTube" and "Zomato" come capitalised instead of as lower-case chat spellings.)
    _, ents = common.read_combined(common.WORDLISTS / "main_en_US.combined.gz")
    taken = {w.lower() for w in ents}
    import build_hi
    for r in build_hi.dak_romanisations(data).values():
        taken |= {w for w, c in r.items() if c >= 2}
    taken |= build_hi.core_words()
    common_en ={w.lower() for w, e in ents.items() if e.f >= 140}
    entries = []
    dropped = risky = 0
    for w, f in best.items():
        lw = w.lower()
        if lw in taken:
            dropped += 1
            continue
        if too_risky(w, f, common_en):
            risky += 1
            continue
        entries.append(common.Entry(w, f, common.looks_offensive(w)))
    by_kind = collections.Counter(kinds[e.word] for e in entries)
    print(f"names {len(entries)} ({dict(by_kind)}); {dropped} left to the main dictionaries, "
          f"{risky} short or one key from a common word left out")
    for w in ("Zomato", "Swiggy", "Flipkart", "Paytm", "WhatsApp", "YouTube", "Infosys", "Tata", "Kolkata", "Howrah",
              "Gariahat", "Ballygunge", "Behala", "Andheri", "Bandra", "Koramangala", "Indiranagar", "Chandni",
              "Dakshineswar", "Bengaluru", "Calcutta", "Bombay", "Gurugram", "Noida", "Tokyo", "Paris", "Nike"):
        print(f"  {w}={best.get(w, '-') if w.lower() not in taken else 'main'}", end="")
    print()

    write_names({e.word: e.f for e in entries}, args)


if __name__ == "__main__":
    main()
