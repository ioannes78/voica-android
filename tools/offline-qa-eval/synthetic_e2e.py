"""Generate and verify an original, offline, disposable importer smoke corpus."""
import hashlib
import json
import subprocess
import sys
import tempfile
from pathlib import Path

PER_SPLIT = 8
SPLITS = ("development", "holdout")


def fixture():
    data = []
    subjects = (("冷却压力", "六百千帕"), ("校准周期", "每周三次"),
                ("培训地点", "青竹会议室"), ("交付期限", "下周五"))
    for i in range(64):
        subject, value = subjects[i % len(subjects)]
        start = (1, 119, 156, 241)[(i // 4) % 4]
        answer = subject + "为" + value
        prefix = "甲" * (start - 1) + "😀"
        context = prefix + answer + "。" + "乙" * 170 + f"。原创样本{i}。"
        data.append({"title": f"原创合成记录{i}", "paragraphs": [{
            "context": context, "qas": [{"id": f"synthetic-e2e-{i}",
                "question": subject + "是什么？", "answers": [
                    {"text": answer, "answer_start": start},
                    {"text": value, "answer_start": start + len(subject) + 1}]}]}]})
    return {"data": data}


def generate(output):
    importer = Path(__file__).with_name("import_cmrc2018.py")
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        source = tmp / "original.json"
        source.write_text(json.dumps(fixture(), ensure_ascii=False), encoding="utf-8")
        args = [sys.executable, str(importer), str(source)]
        denied = subprocess.run(args + [str(tmp / "denied"), "--per-split", str(PER_SPLIT)],
                                capture_output=True, text=True)
        if (denied.returncode == 0 or "real data requires documented license review" not in denied.stderr
                or (tmp / "denied").exists()):
            raise RuntimeError("unapproved non-synthetic input was not rejected")
        for target in (output, tmp / "repeat"):
            subprocess.run(args + [str(target), "--synthetic", "--per-split", str(PER_SPLIT)], check=True)
        for name in ("manifest.json", "development.jsonl", "holdout.jsonl"):
            if (output / name).read_bytes() != (tmp / "repeat" / name).read_bytes():
                raise RuntimeError("non-deterministic output: " + name)
        manifest = json.loads((output / "manifest.json").read_text(encoding="utf-8"))
        if (manifest["synthetic"] is not True or manifest["sourceCommit"] is not None
                or manifest["licenseReview"] is not None or manifest["rejected"]
                or manifest["inputSha256"] != hashlib.sha256(source.read_bytes()).hexdigest()):
            raise RuntimeError("invalid synthetic manifest")
        rows = {}
        for split in SPLITS:
            name = split + ".jsonl"
            payload = (output / name).read_bytes()
            if hashlib.sha256(payload).hexdigest() != manifest["outputSha256"][name]:
                raise RuntimeError("output hash mismatch")
            rows[split] = [json.loads(line) for line in payload.splitlines()]
            if len(rows[split]) != PER_SPLIT:
                raise RuntimeError("unexpected split size")
            for row in rows[split]:
                if row["split"] != split or row["synthetic"] is not True or row["sourceCommit"] is not None:
                    raise RuntimeError("unexpected row metadata")
                for answer in row["answers"]:
                    if row["context"][answer["start"]:answer["endExclusive"]] != answer["text"]:
                        raise RuntimeError("span mismatch")
        for key in ("questionId", "articleId", "groupId", "contextHash"):
            if {r[key] for r in rows[SPLITS[0]]} & {r[key] for r in rows[SPLITS[1]]}:
                raise RuntimeError("cross-split overlap: " + key)
        starts = {r["answers"][0]["start"] for split in SPLITS for r in rows[split]}
        if starts != {1, 119, 156, 241}:
            raise RuntimeError("smoke corpus lost boundary coverage")
        print(f"QA_EXTERNAL_PY synthetic=true perSplit={PER_SPLIT} total={2*PER_SPLIT} deterministic=true disjoint=true spans=true licenseGate=true")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: synthetic_e2e.py NEW_OUTPUT_DIR")
    generate(Path(sys.argv[1]))
