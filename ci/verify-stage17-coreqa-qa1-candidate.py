#!/usr/bin/env python3
"""QA1 build evidence for the first approved speech package, not admission."""
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

CATALOG = "assets/coreqa-pinned-model-catalog.json"
CATALOG_SHA = "58c6399afdc9898482d040abb585f74d8437b4a5eaaaf6728d471c212318614a"
MODEL_ID = "zipformer-small-bilingual"
PACKAGE_NAME = "zipformer-small-bilingual-2023-02-16-voica-r1.zip"
PACKAGE_URL = "https://github.com/ioannes78/voica-model-channel/releases/download/candidate-small-bilingual-r1/" + PACKAGE_NAME
PACKAGE_BYTES = 52405607
PACKAGE_SHA = "8e75023f9929d7a5866c8b988f6a99be22ca450580cdf41aa1b6964450cb30e9"
FILES = {
    "encoder.int8.onnx": (42980793, "db6f51551762e40e549166fe041ea3e45464370b595e9ad23f06478ec3794fbb"),
    "decoder.onnx": (13877276, "89be509a83175261695bdef5fd1c7b9ab1129a663d1284e7ba9f8507b21e0906"),
    "joiner.int8.onnx": (3228485, "bdda356d6f9b8c2d7cee9ee0e26075fa537490f7fd06520be408d287073667b9"),
    "tokens.txt": (56317, "a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3"),
}

def check_first_model(catalog):
    models = [m for m in catalog["models"] if m["modelId"] == MODEL_ID]
    assert len(models) == 1, "QA1 requires exactly one first model descriptor"
    m = models[0]
    assert (m["version"], m["revision"], m["kind"], m["sourceType"]) == (
        "2023-02-16", 1, "ASR_STREAMING", "MANAGED_DOWNLOAD")
    assert m["runtimeId"] == "sherpa-onnx" and m["runtimeVersionMin"] == "1.13.8"
    assert m["compatibility"]["abis"] == ["arm64-v8a"]
    assert m["autoUpdateEligible"] is False and m["builtinAssetPath"] is None
    assert m["download"] == {
        "packageFormat": "ZIP", "url": PACKAGE_URL, "mirrors": [],
        "sizeBytes": PACKAGE_BYTES, "sha256": PACKAGE_SHA,
    }
    files = m["files"]
    assert len(files) == len(FILES) and all(f["relativePath"] == f["packagePath"] for f in files)
    assert {f["relativePath"]: (f["sizeBytes"], f["sha256"]) for f in files} == FILES
    assert m["installedSizeBytes"] == sum(size for size, _ in FILES.values()) == 60142871

def stream_sha(stream):
    digest = hashlib.sha256()
    while chunk := stream.read(1024 * 1024):
        digest.update(chunk)
    return digest.hexdigest()

def check_no_first_model_payload(archive):
    # This detects exact pinned payloads as individual APK entries; not arbitrary
    # re-encoding or nested archives. Existing source/manifest gates still apply.
    pinned = {(PACKAGE_BYTES, PACKAGE_SHA), *FILES.values()}
    sizes = {size for size, _ in pinned}
    for entry in archive.infolist():
        assert entry.filename.rsplit("/", 1)[-1] != PACKAGE_NAME, "QA1 package must stay external"
        if entry.file_size in sizes:
            with archive.open(entry) as data:
                assert (entry.file_size, stream_sha(data)) not in pinned, "QA1 pinned payload must stay external"

def verify(apk):
    with zipfile.ZipFile(apk) as archive:
        entries = [e for e in archive.infolist() if e.filename == CATALOG]
        assert len(entries) == 1 and entries[0].file_size == 29589
        raw = archive.read(entries[0])
        assert hashlib.sha256(raw).hexdigest() == CATALOG_SHA
        check_first_model(json.loads(raw))
        check_no_first_model_payload(archive)
    with apk.open("rb") as stream:
        return stream_sha(stream)

def main():
    apk = Path(sys.argv[1])
    checkout, pr_head, tree = sys.argv[2:5]
    assert all(re.fullmatch(r"[0-9a-f]{40}", value) for value in (checkout, pr_head, tree))
    digest = verify(apk)
    # Existing release artifact check verifies QA signing; this logs the actual
    # ephemeral CI artifact, never an APK delivery or installed-model proof.
    print(f"COREQA_QA1_BUILD_EVIDENCE checkout={checkout} prHead={pr_head} tree={tree} "
          f"apkBytes={apk.stat().st_size} apkSha256={digest} "
          f"modelId={MODEL_ID} expectedZipBytes={PACKAGE_BYTES} expectedZipSha256={PACKAGE_SHA} "
          "metadataOnly=true exactPayloadEntriesAbsent=true buildIdentity=ci-fast "
          "locked=true publish=false deviceExecution=false")

if __name__ == "__main__":
    main()
