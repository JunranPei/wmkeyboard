"""Create shared, deterministic inputs; keep diagnostic and corpus cases separate."""
import csv
import hashlib
import json
from pathlib import Path

OUT = Path(r"D:\.gradle\smileboard-libime-benchmark")
CORPUS = Path(r"D:\.gradle\smileboard-pinyin-host-test\pinyin_eval.tsv")
NEIGHBOURS = dict(zip("qwertyuiopasdfghjklzxcvbnm", [
    "wa", "qeas", "wrsd", "etdf", "ryfg", "tugh", "yihj", "uojk", "ipkl", "ol",
    "qwsz", "adwezx", "sferxc", "dgrtcv", "fhtyvb", "gjyubn", "hkuinm", "jliom", "kop",
    "asx", "zcsd", "xvdf", "cbfg", "vngh", "bmhj", "njk"]))
rows = []
def add(key, kind, text, expected, source):
    rows.append([key, kind, text, expected, source])

for key, text, expected in [
    ("face-clean", "lianbijiaoda", "脸比较大"),
    ("face-neighbour", "liqnbijiaoda", "脸比较大"),
    ("training-clean", "xunlian", "训练"),
    ("training-invalid", "xunliqn", "训练"),
    ("training-valid", "xunluan", "训练"),
    ("mess-clean", "luanqibazao", "乱七八糟"),
    ("mess-invalid", "liqnqibazao", "乱七八糟"),
    ("mess-valid", "lianqibazao", "乱七八糟"),
    ("today-clean", "wojintian", "我今天"),
    ("today-swap", "wojintain", "我今天"),
    ("hello-clean", "nihao", "你好"),
    ("hello-swap", "nihoa", "你好"),
    ("single-lian", "lian", "连"),
    ("single-invalid", "liqn", "连"),
    ("abbreviation", "wbxh", "我不喜欢"),
    ("apostrophe", "xi'an", "西安"),
    ("empty", "", ""),
    ("invalid", "qqqqqq", ""),
]:
    add(key, "diagnostic", text, expected, "conversation")

corpus = [line.split("\t") for line in CORPUS.read_text(encoding="utf-8").splitlines()
          if line and not line.startswith("#")]
for index in range(0, len(corpus), 10):
    pinyin, initials, hanzi, source = corpus[index]
    add(f"corpus-{index}-clean", "corpus-clean", pinyin, hanzi, source)
    add(f"corpus-{index}-initials", "corpus-initials", initials, hanzi, source)
    pos = next((i for i in range(1, min(6, len(pinyin))) if pinyin[i] in NEIGHBOURS), None)
    if pos is not None:
        changed = pinyin[:pos] + NEIGHBOURS[pinyin[pos]][0] + pinyin[pos+1:]
        add(f"corpus-{index}-neighbour", "corpus-neighbour", changed, hanzi, source)
    pos = next((i for i in range(1, min(5, len(pinyin)-1))
                if pinyin[i] != pinyin[i+1] and "'" not in pinyin[i:i+2]), None)
    if pos is not None:
        changed = pinyin[:pos] + pinyin[pos+1] + pinyin[pos] + pinyin[pos+2:]
        add(f"corpus-{index}-swap", "corpus-swap", changed, hanzi, source)

OUT.mkdir(exist_ok=True, parents=True)
with (OUT / "cases.tsv").open("w", encoding="utf-8", newline="") as f:
    writer = csv.writer(f, delimiter="\t", lineterminator="\n")
    writer.writerows(rows)
(OUT / "case-manifest.json").write_text(json.dumps({
    "corpus": str(CORPUS), "corpus_sha256": hashlib.sha256(CORPUS.read_bytes()).hexdigest(),
    "sampling": "every tenth row in file order, starting at 0", "case_count": len(rows),
    "neighbour_map": NEIGHBOURS, "cases_sha256": hashlib.sha256((OUT/"cases.tsv").read_bytes()).hexdigest(),
    "note": "Corpus labels and upstream held-out designation inherited from pinyin_eval.tsv; independence from LibIME training data is unknown. Diagnostic examples are excluded from corpus accuracy."
}, ensure_ascii=False, indent=2), encoding="utf-8")
print("Wrote", len(rows), "cases")
