"""Validate evidence completeness and compare incremental/batch final outputs."""
import csv
import hashlib
import json
from pathlib import Path

BASE = Path(r"D:\.gradle\smileboard-libime-benchmark")
def read(name):
    return list(csv.reader((BASE/name).open(encoding="utf-8-sig"), delimiter="\t"))

cases = {r[0]:r for r in read("cases.tsv")}
assert len(cases) == 1218
manifest = json.loads((BASE/"case-manifest.json").read_text(encoding="utf-8"))
assert hashlib.sha256((BASE/"cases.tsv").read_bytes()).hexdigest() == manifest["cases_sha256"]
summary = json.loads((BASE/"summary.json").read_text(encoding="utf-8"))
for name in ("wm", "libime-off", "libime-qwerty", "libime-shared"):
    rows = read(name + ".tsv")
    assert {r[0] for r in rows} == set(cases), name
    assert not summary[name]["missing"], name
    assert all(len(r)==7 and 0<=int(r[5])<=len(cases[r[0]][2]) for r in rows), name
    assert all(summary[name]["groups"][kind]["n"] == 300 for kind in (
        "corpus-clean", "corpus-initials", "corpus-neighbour", "corpus-swap")), name
    empty = [r for r in rows if r[0]=="empty"]
    assert len(empty)==1 and empty[0][3]=="0" and empty[0][4]=="", name

trace = {r[0]:r[4] for r in read("libime-traces.tsv") if r[3]=="1"}
batch = {r[0]:r[4] for r in read("libime-shared.tsv") if r[3]=="1"}
changed = []
for key,c in cases.items():
    if c[1] != "diagnostic" or not c[2]: continue
    for length in range(1,len(c[2])+1):
        assert f"{key}#{length}" in trace, (key,length)
    if trace[f"{key}#{len(c[2])}"] != batch[key]: changed.append(key)
glide = json.loads((BASE/"glide-summary.json").read_text(encoding="utf-8"))
assert len(glide)==12
assert {r[0] for r in read("wm-glide.tsv")} == {r[0] for r in read("glide-cases.tsv")}
report = {"cases_per_engine":1218, "engine_configurations":4,
          "synthetic_stroke_cases":12, "incremental_prefixes":len(trace),
          "incremental_final_top1_differences":changed, "checks":"passed"}
(BASE/"verification.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
print(json.dumps(report,ensure_ascii=True))
