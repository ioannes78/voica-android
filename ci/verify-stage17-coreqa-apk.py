#!/usr/bin/env python3
"""Fail closed on any unexpected CQ1–CQ4 merged manifest execution surface."""
import hashlib
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

PKG = "io.github.ioannes78.voica.coreqa"
CATALOG_ASSET = "assets/coreqa-pinned-model-catalog.json"
CATALOG_BYTES = 29589
CATALOG_SHA256 = "58c6399afdc9898482d040abb585f74d8437b4a5eaaaf6728d471c212318614a"
NS = "{http://schemas.android.com/apk/res/android}"
def val(node, key, default=None):
    return node.get(NS + key, default)

def check_manifest(root, mode="preflight"):
    assert mode in ("preflight", "library")
    application = "CoreQaPreflightApplication" if mode == "preflight" else "CoreQaLibraryApplication"
    launcher = "CoreQaPreflightActivity" if mode == "preflight" else "CoreQaLibraryActivity"
    assert root.get("package") == PKG
    assert val(root, "sharedUserId") is None
    app = root.find("application")
    assert app is not None
    assert val(app, "name") == "io.github.ioannes78.voica." + application
    assert val(app, "allowBackup") == "false"
    assert val(app, "usesCleartextTraffic") == "false"
    assert val(app, "debuggable", "false") == "false"
    for tag in ("uses-permission", "uses-permission-sdk-23"):
        for perm in root.findall(tag):
            name = val(perm, "name")
            assert name == PKG + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION", f"Unexpected permission: {name}"
    active = []
    for node in app:
        if node.tag not in ("activity", "activity-alias", "service", "receiver", "provider"):
            continue
        name = val(node, "name")
        assert not any(word in name for word in ("Stage17P", "Stage16B", "Stage159", "Stage158", "Stage157", "Stage15Realtime")), name
        if val(node, "enabled", "true") == "false":
            assert val(node, "exported", "false") == "false", name
            if node.tag == "provider":
                assert val(node, "authorities") == PKG + ".fileprovider", name
            continue
        active.append((node.tag, name))
        assert node.tag == "activity" and name == "io.github.ioannes78.voica." + launcher, name
        assert val(node, "exported") == "true"
        assert val(node, "process") is None
        assert any(val(a, "name") == "android.intent.action.MAIN" for a in node.findall("intent-filter/action"))
        assert any(val(a, "name") == "android.intent.category.LAUNCHER" for a in node.findall("intent-filter/category"))
    assert active == [("activity", "io.github.ioannes78.voica." + launcher)], active

def check_catalog_asset(archive, mode):
    entries = [entry for entry in archive.infolist() if entry.filename == CATALOG_ASSET]
    if mode == "preflight":
        assert not entries, "Read-only preflight must not contain product catalog asset"
        return
    assert mode == "library"
    assert len(entries) == 1, "CoreQA product requires exactly one pinned catalog asset"
    entry = entries[0]
    assert entry.file_size == CATALOG_BYTES, "CoreQA catalog asset length mismatch"
    raw = archive.read(entry)
    assert len(raw) == CATALOG_BYTES, "CoreQA catalog asset read length mismatch"
    assert hashlib.sha256(raw).hexdigest() == CATALOG_SHA256, "CoreQA catalog asset SHA mismatch"

def main():
    apk = sys.argv[1]
    xml = subprocess.check_output(["apkanalyzer", "manifest", "print", apk])
    mode = sys.argv[2] if len(sys.argv) > 2 else "preflight"
    check_manifest(ET.fromstring(xml), mode)
    with zipfile.ZipFile(apk) as z:
        assert z.testzip() is None
        abis = {name.split("/")[1] for name in z.namelist()
                if name.startswith("lib/") and name.endswith(".so")}
        assert abis == {"arm64-v8a"}, abis
        check_catalog_asset(z, mode)
        if mode == "library":
            print(f"CORE_QA_PINNED_CATALOG_ASSET PASS bytes={CATALOG_BYTES} sha256={CATALOG_SHA256}")
    print(f"CORE_QA_{mode.upper()}_GATE PASS: one scoped launcher; no jobs or dangerous permissions")
if __name__ == "__main__":
    main()
