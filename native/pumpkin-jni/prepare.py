"""Prepare compact, lossless BPE tables for the optional word-choice models."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import struct
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[2]
MODELS = {
    "pumpkin": (
        "https://huggingface.co/zhiyi-ime/zhiyi-ml-pumpkin-E88M/resolve/f9a337aff0b434f9b0245d190d9ddfef12038d50/onnx/int8/",
        {"tokenizer.json": "609d8f4c067cd3950f88594c5a802616cea245823836ef5848ee4fc40aab5b6f",
         "unified_vocab.json": "10c1035a81af8ae4e4cdd0b9db05b82165afc3ac50083364a56a94970f91dc6b"},
        "pumpkin-bpe.bin",
    ),
    "flash": (
        "https://huggingface.co/zhiyi-ime/zhiyi-ml-flash-E73M/resolve/a186c62e08372738bf16896bd7cf9273a4af7d2f/onnx/int8/",
        {"tokenizer.json": "609d8f4c067cd3950f88594c5a802616cea245823836ef5848ee4fc40aab5b6f",
         "unified_vocab.json": "5b2be1746816ecf73152496f4797e3bff9ba9fee27a36408a46e265d93008e72"},
        "flash-bpe.bin",
    ),
}


def fetch_files(directory, url, files):
    directory.mkdir(parents=True, exist_ok=True)
    for name, digest in files.items():
        path = directory / name
        if not path.exists():
            with urlopen(url + name, timeout=120) as stream, path.with_suffix(".part").open("wb") as out:
                shutil.copyfileobj(stream, out)
            path.with_suffix(".part").replace(path)
        with path.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError(f"Unexpected SHA256 for {path}")


def make_bpe(model_dir, destination):
    model = json.loads((model_dir / "tokenizer.json").read_text("utf8"))["model"]
    vocab = model["vocab"]
    units = json.loads((model_dir / "unified_vocab.json").read_text("utf8"))["units"]
    syllables = [(s, i) for i, s in enumerate(units) if s.startswith(("f:", "p:")) and s[2:].isascii()]
    symbols = sorted((ord(s), i) for s, i in vocab.items() if len(s) == 1 and (s == "▁" or ord(s) >= 0x3400))
    reachable = {i for _, i in symbols}
    pairs = []
    for rank, (a, b) in enumerate(model["merges"]):
        if vocab[a] in reachable and vocab[b] in reachable:
            pairs.append((vocab[a], vocab[b], rank, vocab[a + b]))
            reachable.add(vocab[a + b])
    with destination.open("wb") as out:
        out.write(struct.pack(">III", len(syllables), len(symbols), len(pairs)))
        for s, i in syllables:
            out.write(struct.pack(">H", len(s)) + s.encode("ascii") + struct.pack(">I", i))
        for row in symbols:
            out.write(struct.pack(">II", *row))
        for row in sorted(pairs):
            out.write(struct.pack(">IIII", *row))
    print(destination.name, len(syllables), len(symbols), len(pairs))


def prepare(source, dest):
    dest.mkdir(parents=True, exist_ok=True)
    (dest / "pumpkin-1202-w8.onnx").unlink(missing_ok=True)
    for name, (url, files, output) in MODELS.items():
        model_dir = source / name
        fetch_files(model_dir, url, files)
        make_bpe(model_dir, dest / output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", nargs="?", type=Path, default=ROOT / "build/pumpkin-source")
    parser.add_argument("destination", nargs="?", type=Path, default=ROOT / "core/input/build/generated/pumpkinAssets/libime")
    args = parser.parse_args()
    prepare(args.source, args.destination)
