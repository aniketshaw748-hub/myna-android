# SPDX-License-Identifier: GPL-3.0-only
"""Downloads every source Myna's dictionaries are built from into one folder OUTSIDE the repository
(about 3.5 GB while downloading, about 1.2 GB after it unpacks what it needs and deletes the archives).
Nothing downloaded is executed except dicttool_aosp.jar (HeliBoard's dictionary compiler, from its official
repository) by common.compile_dict. Scan the folder before building, e.g. on Windows:

    "C:\\Program Files\\Windows Defender\\MpCmdRun.exe" -Scan -ScanType 3 -File <folder>

and delete the folder when done. Sources and licences: ../SOURCES.md.

    python fetch.py <folder>
then
    python build_en.py --data <folder>
    python build_en.py --data <folder> --region GB
    python build_names.py --data <folder>
    python build_hi.py --data <folder> --bench-test <bench>/data/hi_test.txt
"""
import shutil
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

GH_RAW = "https://raw.githubusercontent.com"
HELI = "https://codeberg.org/Helium314/aosp-dictionaries/raw/branch/main"
HF = "https://huggingface.co/datasets"
LEIPZIG = "https://downloads.wortschatz-leipzig.de/corpora"
GEONAMES = "https://download.geonames.org/export/dump"
FILES = [
    ("heli/main_en_US.combined", f"{HELI}/wordlists/main_en_US.combined"),
    ("heli/main_en_US__experimental.combined", f"{HELI}/wordlists/main_en_US__experimental.combined"),
    ("heli/main_en_GB.combined", f"{HELI}/wordlists/main_en_GB.combined"),
    ("heli/main_en_GB__experimental.combined", f"{HELI}/wordlists/main_en_GB__experimental.combined"),
    ("heli/dicttool_aosp.jar", f"{HELI}/dicttool_aosp.jar"),
    ("hermit/en_full.txt", f"{GH_RAW}/hermitdave/FrequencyWords/master/content/2018/en/en_full.txt"),
    ("leipzig/eng_news_2024_1M.tar.gz", f"{LEIPZIG}/eng_news_2024_1M.tar.gz"),
    ("leipzig/eng_newscrawl-public_2018_1M.tar.gz", f"{LEIPZIG}/eng_newscrawl-public_2018_1M.tar.gz"),
    ("hin/PHINC.csv", f"{HF}/LingoIITGN/PHINC/resolve/main/PHINC.csv"),
    ("hin/HinGE.csv", f"{HF}/LingoIITGN/HinGE/resolve/main/HinGE.csv"),
    ("hin/cmu_dog_train.parquet", f"{HF}/festvox/cmu_hinglish_dog/resolve/main/data/train-00000-of-00001.parquet"),
    ("hin/cmu_dog_validation.parquet", f"{HF}/festvox/cmu_hinglish_dog/resolve/main/data/validation-00000-of-00001.parquet"),
    ("hin/cmu_dog_test.parquet", f"{HF}/festvox/cmu_hinglish_dog/resolve/main/data/test-00000-of-00001.parquet"),
    ("hin/everyday_conversations.csv",
     f"{HF}/Abhishekcr448/Hinglish-Everyday-Conversations-1M/resolve/main/hinglish_conversations.csv"),
    ("hin/hinglish_top.zip", "https://codeload.github.com/google-research-datasets/Hinglish-TOP-Dataset/zip/refs/heads/main"),
    ("dakshina/dakshina.tar", "https://storage.googleapis.com/gresearch/dakshina/dakshina_dataset_v1.0.tar"),
    ("geonames/cities1000.zip", f"{GEONAMES}/cities1000.zip"),
    ("geonames/IN.zip", f"{GEONAMES}/IN.zip"),
    ("geonames/countryInfo.txt", f"{GEONAMES}/countryInfo.txt"),
    ("geonames/admin1CodesASCII.txt", f"{GEONAMES}/admin1CodesASCII.txt"),
]


def get(url, out: Path):
    if out.exists() and out.stat().st_size > 0:
        return
    out.parent.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(url, headers={"User-Agent": "myna-dictionary-build/1.0"})
    with urllib.request.urlopen(req, timeout=300) as r, open(out.with_suffix(out.suffix + ".part"), "wb") as f:
        shutil.copyfileobj(r, f, 1 << 20)
    out.with_suffix(out.suffix + ".part").replace(out)
    print("got", out, out.stat().st_size, flush=True)


def main():
    root = Path(sys.argv[1])
    for rel, url in FILES:
        get(url, root / rel)
    # unpack only data files, then drop the archives
    for name in ("eng_news_2024_1M", "eng_newscrawl-public_2018_1M"):
        tgz = root / "leipzig" / f"{name}.tar.gz"
        if tgz.exists():
            with tarfile.open(tgz) as t:
                members = [m for m in t.getmembers() if m.isfile() and m.name.endswith(("-words.txt", "-co_n.txt"))]
                t.extractall(root / "leipzig", members=members, filter="data")
            tgz.unlink()
    tar = root / "dakshina" / "dakshina.tar"
    if tar.exists():
        keep = ("dakshina_dataset_v1.0/hi/lexicons/", "dakshina_dataset_v1.0/hi/romanized/",
                "dakshina_dataset_v1.0/hi/native_script_wikipedia/hi.wiki-filt.train.text.shuf.txt.gz",
                "dakshina_dataset_v1.0/README.md")
        with tarfile.open(tar) as t:
            members = [m for m in t.getmembers() if m.isfile() and m.name.startswith(keep)]
            t.extractall(root / "dakshina", members=members, filter="data")
        tar.unlink()
    z = root / "hin" / "hinglish_top.zip"
    if z.exists():
        with zipfile.ZipFile(z) as f:
            f.extractall(root / "hin" / "top")
    for name in ("cities1000", "IN"):
        z = root / "geonames" / f"{name}.zip"
        if z.exists():
            with zipfile.ZipFile(z) as f:
                f.extract(f"{name}.txt", root / "geonames")
    print("done. Scan", root, "with your antivirus before building.")


if __name__ == "__main__":
    main()
