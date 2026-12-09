"""Download a digest-recorded Debian image for the isolated WSL benchmark."""
import hashlib
import json
import shutil
import urllib.request
from pathlib import Path

DEST = Path(r"D:\.gradle\smileboard-libime-benchmark")
DEST.mkdir(parents=True, exist_ok=True)
token_url = "https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/debian:pull"
with urllib.request.urlopen(token_url, timeout=60) as response:
    token = json.load(response)["token"]
headers = {"Authorization": "Bearer " + token,
           "Accept": "application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.docker.distribution.manifest.v2+json"}

def manifest(ref):
    request = urllib.request.Request("https://registry-1.docker.io/v2/library/debian/manifests/" + ref, headers=headers)
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response), response.headers.get("Docker-Content-Digest")

index, index_digest = manifest("unstable-slim")
ref = next(x["digest"] for x in index["manifests"]
           if x.get("platform", {}).get("architecture") == "amd64"
           and x["platform"].get("os") == "linux")
image, digest = manifest(ref)
record = {"image": "docker.io/library/debian:unstable-slim", "index_digest": index_digest,
          "manifest_digest": digest, "manifest": image}
(DEST / "image-manifest.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
for i, layer in enumerate(image["layers"]):
    target = DEST / f"layer-{i}.tar.gz"
    expected = layer["digest"].split(":", 1)[1]
    if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() == expected:
        print("Reusing verified layer", i, flush=True)
        continue
    request = urllib.request.Request("https://registry-1.docker.io/v2/library/debian/blobs/" + layer["digest"], headers=headers)
    with urllib.request.urlopen(request, timeout=120) as response, target.open("wb") as output:
        shutil.copyfileobj(response, output)
    assert hashlib.sha256(target.read_bytes()).hexdigest() == expected
    print("Downloaded and verified", target.name, target.stat().st_size, flush=True)
print("Manifest", digest, flush=True)
