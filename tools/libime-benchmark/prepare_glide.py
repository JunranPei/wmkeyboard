"""Synthetic stroke evidence, supplied directly to the production composer API."""
import csv
from pathlib import Path

BASE = Path(r"D:\.gradle\smileboard-libime-benchmark")
rows = [
    ("glide-face", "liqnbijiaoda", "脸比较大", 0, "liqn", "lian"),
    ("glide-training", "xunluan", "训练", 3, "luan", "lian"),
    ("glide-mess", "lianqibazao", "乱七八糟", 0, "lian", "luan"),
    ("glide-clean", "lianbijiaoda", "脸比较大", 0, "lian", "luan"),
]
with (BASE / "glide-cases.tsv").open("w", encoding="utf-8", newline="") as f:
    writer = csv.writer(f, delimiter="\t", lineterminator="\n")
    for key, text, expected, start, typed, alternate in rows:
        writer.writerow([key + "-control", "synthetic-glide", text, expected, "no-stroke-control"])
        for penalty in (-0.5, -6.0):
            writer.writerow([key + str(penalty), "synthetic-glide", text, expected,
                             "synthetic-not-touch", start, typed, alternate, penalty])
print("Wrote 12 paired stroke cases")
