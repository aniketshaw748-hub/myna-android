# Myna's built-in dictionaries: sources, licences, how to rebuild

Myna ships four dictionaries it builds itself (in `app/src/main/assets/dicts/`):

| file | what | words | next-word pairs |
|---|---|---|---|
| `main_en-US.dict` | English (US) | 164,189 | about 618,000 |
| `main_en-GB.dict` | English (UK spelling); also what phones set to English (India) get | 166,701 | about 593,000 |
| `main_hi-Latn.dict` | Hinglish (Hindi in English letters) | 63,211 | about 74,800 |
| `names_en.dict` | names add-on: companies, brands, apps, places, in plain letters | 17,124 | none |

A phone set to English (India) has no `en-IN` dictionary, so HeliBoard takes the first English one that fits (asset names are listed alphabetically),
`main_en-GB.dict` (British spelling, which Indian English uses). The word lists the `.dict` files are compiled from are in
`wordlists/` (`.combined.gz`, HeliBoard's text format), so a `.dict` can be rebuilt or inspected without
downloading anything.

## Licence of the dictionaries

The word lists and `.dict` files are derived from the sources below. Because some of them are share-alike
(CC BY-SA), the dictionaries as a whole are distributed under **CC BY-SA 4.0** (`../LICENSE-CC-BY-SA-4.0`),
which may be combined with Myna's GPL-3.0 code (CC BY-SA 4.0 is one-way compatible with GPLv3). The build
scripts in `scripts/` are GPL-3.0 like the rest of Myna.

## Sources

### English (`main_en-US.dict`, `main_en-GB.dict`)

The UK list is built the same way from the AOSP and experimental en_GB lists (`build_en.py --region GB`); it
borrows the AOSP en_US next-word pairs where both words exist and leaves out American spellings whose British
form it has ("center" when it has "centre").

| source | used for | licence |
|---|---|---|
| HeliBoard / AOSP en_US and en_GB word lists, `wordlists/main_en_US.combined` and `main_en_GB.combined` from https://codeberg.org/Helium314/aosp-dictionaries (originally https://github.com/openboard-team/openboard, AOSP LatinIME) | the base vocabulary (all 160,715 words kept), offensive-word flags, shortcuts, 451,541 next-word pairs | Apache-2.0 (AOSP) |
| HeliBoard experimental en_US and en_GB word lists, `wordlists/main_en_US__experimental.combined` and `main_en_GB__experimental.combined` from the same repository, built from Leipzig corpora | extra words that real text attests (2,927 US, 8,858 UK) | source lists CC BY 4.0 |
| Leipzig Corpora Collection, `eng_news_2024_1M` and `eng_newscrawl-public_2018_1M`, https://wortschatz.uni-leipzig.de/en/download/English (D. Goldhahn, T. Eckart, U. Quasthoff: Building Large Monolingual Dictionaries at the Leipzig Corpora Collection, LREC 2012) | half of each word's frequency; new words; 166,409 next-word pairs from the left-neighbour co-occurrence lists | CC BY 4.0 |
| HermitDave FrequencyWords, `content/2018/en/en_full.txt`, https://github.com/hermitdave/FrequencyWords (word counts from OpenSubtitles 2018, http://www.opensubtitles.org/, via OPUS, P. Lison and J. Tiedemann 2016) | the other half of each word's frequency (subtitles read like chat) | content CC BY-SA 4.0 |
| `scripts/en_chat_words.txt` | 35 chat words news and subtitles lack (lol, idk, btw, ok, ur...) | written for Myna |

### Hinglish (`main_hi-Latn.dict`)

| source | used for | licence |
|---|---|---|
| CMU Hinglish Document Grounded Conversations, https://huggingface.co/datasets/festvox/cmu_hinglish_dog (train + validation; Hinglish version of CMU DoG, Zhou, Prabhumoye and Black 2018) | words, frequencies (weight 0.30), next-word pairs | CC BY-SA 3.0 and GFDL (used under CC BY-SA 3.0, adapted under CC BY-SA 4.0) |
| PHINC: A Parallel Hinglish Social Media Code-Mixed Corpus, https://huggingface.co/datasets/LingoIITGN/PHINC (Srivastava and Singh 2020); the 300 sentences of the keyboard benchmark's test set are left out | words, frequencies (0.25), pairs | CC BY 4.0 |
| HinGE, https://huggingface.co/datasets/LingoIITGN/HinGE (Srivastava and Singh 2021), human-written Hinglish | words, frequencies (0.10), pairs | CC BY 4.0 |
| Hinglish-TOP, https://github.com/google-research-datasets/Hinglish-TOP-Dataset (Agarwal et al. 2022), human and generated queries | words, frequencies (0.05), pairs | Apache-2.0 |
| Dakshina dataset v1.0, https://github.com/google-research-datasets/dakshina (Roark et al. 2020): Hindi romanisation lexicons, romanised Wikipedia sentences, Hindi Wikipedia text | words (romanisations written by annotators), frequencies (0.05 sentences + 0.10 Wikipedia spelled out with those romanisations) | CC BY-SA 4.0 |
| Hinglish Everyday Conversations 1M, https://huggingface.co/datasets/Abhishekcr448/Hinglish-Everyday-Conversations-1M (generated with GPT-4o-mini) | frequencies only (0.15) and pairs; it never brings in a word | MIT |
| `scripts/hinglish_core.txt` | everyday words, slang and chat short forms that must be in (each still has to appear in the corpora above) | written for Myna |
| Wikipedia, "Lists of common misspellings/For machines", https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings/For_machines, copied to `scripts/en_misspellings.txt` | English typos from tweets kept OUT of the Hinglish list (`scripts/misspellings.py`, with a one-edit-from-common-English rule and a hand-checked keep list): 511 words such as teh, hte, freind, seperate | CC BY-SA 4.0 |

### Names add-on (`names_en.dict`)

| source | used for | licence |
|---|---|---|
| Wikidata, https://www.wikidata.org, via https://query.wikidata.org: companies, brands, apps, websites, airlines, banks, TV channels (44 classes; world: 20+ Wikipedia language editions, India: 3+) | names, weighted by number of Wikipedia editions | CC0 |
| GeoNames, https://www.geonames.org (`cities1000`, `IN`, `countryInfo`, `admin1CodesASCII`) | countries, capitals, Indian states and districts, Indian towns, world cities over 50,000 people, neighbourhoods and landmarks of Kolkata, Mumbai, Delhi and Bengaluru | CC BY 4.0 |

### Used only to measure, never shipped

hinglishNorm (https://github.com/piyushmakhija5/hinglishNorm, Makhija et al. 2020) and L3Cube HingCorpus are
licensed for non-commercial use only. `bench/coverage.py` may read hinglishNorm from a local copy to count how
many real chat words the dictionaries know; nothing from it goes into any file here. The benchmark's own test
sentences (PHINC test split, CMU Hinglish DoG test split) are kept out of the build.

## Rebuild

Needs Python 3.10+ with `pyarrow`, and Java.

    python scripts/fetch.py <data folder outside the repo>      # downloads ~3.5 GB, keeps ~1.2 GB
    (scan the folder with your antivirus)
    python scripts/build_en.py    --data <data folder>
    python scripts/build_en.py    --data <data folder> --region GB
    python scripts/build_names.py --data <data folder>             # queries Wikidata once, caches the answer
    python scripts/build_hi.py    --data <data folder> --bench-test <keyboard-research>/bench/data/hi_test.txt
    (build_hi.py ends by leaving out English misspellings; `scripts/misspellings.py --data <data folder>` re-applies
    that step alone to the committed Hinglish word list)

Order matters: names leave English words to the English list; Hinglish leaves names to the names list.
Each script writes `wordlists/<name>.combined.gz` and compiles it with HeliBoard's `dicttool_aosp.jar`
(`makedict`, binary format v2, the format the app reads; it holds next-word pairs but no 3-word sequences).
To only recompile a word list: `common.compile_dict("wordlists/x.combined.gz", "out.dict", "<path>/dicttool_aosp.jar")`.

The value of a word is `248.3 + 8 * log2(share of running words)`, clamped to 1..254 (`scripts/common.py`): 8 points
mean twice as common, as in HeliBoard's engine; 248.3 keeps the overall level of the old English list, so the
autocorrect thresholds keep their meaning. Hinglish uses the same scale, so the two languages compete fairly;
names sit in a band of 60..120.

Names are kept in plain letters only: a name with accents ("Brasília", "Pātan") is replaced by its plain spelling
when English text (Leipzig, subtitles) writes it that way at least 20 times, and left out otherwise; the keyboard
matches accents loosely, so "pata" could otherwise turn into "Pātan". In the app, autocorrect picks a word of the
names add-on only when it is the typed word in other capitals or without accents ("zomato" -> "Zomato"); any other
name is offered as a suggestion only (`MynaNames.kt`, used by `Suggest.shouldBeAutoCorrected` and
`MynaAimAssist`). `build_names.py --refilter` re-applies the plain-letters rule to the committed word list.

Benchmarks: `bench/dict_bench.py` (typing accuracy, needs the keyboard research benchmark) and
`bench/coverage.py`. Results of the first build: `design/keyboard-research/bench/dict_results.md` in the Myna
workspace.
