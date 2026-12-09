"""Aggregate exact full-input accuracy, keeping diagnostics out of corpus totals."""
import csv
import hashlib
import json
import math
from collections import defaultdict
from pathlib import Path

BASE = Path(r"D:\.gradle\smileboard-libime-benchmark")
cases = {r[0]: dict(zip(["id", "kind", "input", "expected", "source"], r))
         for r in csv.reader((BASE/"cases.tsv").open(encoding="utf-8-sig"), delimiter="\t")}

def quantile(values, q):
    values = sorted(values)
    return values[min(len(values)-1, max(0, math.ceil(len(values)*q)-1))] / 1000 if values else None

summary = {}
diagnostics = {}
for path in sorted(BASE.glob("*.tsv")):
    if path.name in ("cases.tsv", "packages.tsv"): continue
    results = defaultdict(list)
    with path.open(encoding="utf-8-sig") as f:
        for r in csv.reader(f, delimiter="\t"):
            if len(r) != 7 or r[0] not in cases: continue
            results[r[0]].append({"profile": r[1], "us": float(r[2]), "rank": int(r[3]),
                                 "text": r[4], "consumed": int(r[5]), "score": r[6]})
    if not results: continue
    missing = sorted(set(cases)-set(results))
    groups = {}
    for kind in sorted({c["kind"] for c in cases.values()}):
        ids = [key for key,c in cases.items() if c["kind"]==kind and c["expected"]]
        ranks = []
        for key in ids:
            matches = [r["rank"] for r in results[key] if r["rank"] > 0 and r["text"] == cases[key]["expected"]
                       and r["consumed"] == len(cases[key]["input"])]
            ranks.append(min(matches) if matches else None)
        times = [results[key][0]["us"] for key in ids if results[key]]
        groups[kind] = {"n":len(ids), "top1":sum(r==1 for r in ranks),
                        "top5":sum(r is not None and r<=5 for r in ranks),
                        "top20":sum(r is not None and r<=20 for r in ranks),
                        "p50_ms":quantile(times,0.5), "p95_ms":quantile(times,0.95),
                        "max_ms":max(times)/1000 if times else None}
    summary[path.stem] = {"groups":groups,"missing":missing,
                          "sha256":hashlib.sha256(path.read_bytes()).hexdigest()}
    diagnostics[path.stem] = {key:{"input":c["input"], "expected":c["expected"],
                                  "top20":results[key]} for key,c in cases.items() if c["kind"]=="diagnostic"}
(BASE/"summary.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding="utf-8")
(BASE/"diagnostics.json").write_text(json.dumps(diagnostics,ensure_ascii=False,indent=2),encoding="utf-8")
glide_cases = list(csv.reader((BASE/"glide-cases.tsv").open(encoding="utf-8-sig"), delimiter="\t"))
glide_results = defaultdict(list)
for r in csv.reader((BASE/"wm-glide.tsv").open(encoding="utf-8-sig"), delimiter="\t"):
    glide_results[r[0]].append({"rank":int(r[3]), "text":r[4], "consumed":int(r[5])})
glide_summary = []
for c in glide_cases:
    matches = [r["rank"] for r in glide_results[c[0]] if r["text"]==c[3] and r["consumed"]==len(c[2])]
    glide_summary.append({"id":c[0], "input":c[2], "expected":c[3], "stroke":c[5:],
                          "top1":glide_results[c[0]][0]["text"],
                          "expected_rank":min(matches) if matches else None, "top20":glide_results[c[0]]})
(BASE/"glide-summary.json").write_text(json.dumps(glide_summary,ensure_ascii=False,indent=2),encoding="utf-8")
print(json.dumps(summary,ensure_ascii=False,indent=2))
