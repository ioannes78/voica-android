"""Offline, stdlib-only CMRC SQuAD-style importer. No network access."""
import argparse
import hashlib
import json
import unicodedata
from pathlib import Path

COMMIT = "c0eb1b6ba219847457e6af3180da722bbeb656af"
def digest(s):
    return hashlib.sha256(s.encode("utf-8")).hexdigest()

def canonical(s):
    return "".join(unicodedata.normalize("NFKC", s).split()).casefold()

def convert(raw, seed, per_split):
    if not isinstance(raw, dict) or not isinstance(raw.get("data"), list):
        raise ValueError("expected SQuAD data array")
    if type(per_split) is not int or per_split < 1:
        raise ValueError("positive per_split required")
    rows, rejected, seen = [], [], set()
    parents = {}
    def find(x):
        parents.setdefault(x, x)
        while parents[x] != x:
            parents[x] = parents[parents[x]]
            x = parents[x]
        return x
    def union(a, b):
        a, b = find(a), find(b)
        if a != b:
            parents[max(a,b)] = min(a,b)
    def reject(qid, reason):
        rejected.append({"questionId": qid, "reason": reason})
    for article in raw["data"]:
        title = article["title"]
        if not isinstance(title, str) or not canonical(title):
            raise ValueError("article title required")
        aid = digest(canonical(title))
        find(aid)
        for para in article["paragraphs"]:
            context = para["context"]
            if not isinstance(context, str) or not canonical(context):
                raise ValueError("nonempty context required")
            ch = digest(canonical(context))
            union(aid, "context:" + ch)
            for qa in para["qas"]:
                qid = qa["id"]
                if not isinstance(qid, str) or not qid.strip() or qid in seen:
                    raise ValueError("invalid or duplicate question ID")
                seen.add(qid)
                question = qa["question"]
                if not isinstance(question, str) or not question.strip() or len(question) > 512:
                    reject(qid, "invalid_question")
                    continue
                answers = []
                for ans in qa["answers"]:
                    start, text = ans.get("answer_start"), ans.get("text")
                    if (type(start) is not int or not isinstance(text, str) or not text.strip()
                        or start < 0 or start + len(text) > len(context)
                        or context[start:start+len(text)] != text):
                        reject(qid, "invalid_answer_span")
                        continue
                    item = {"text": text, "start": start, "endExclusive": start + len(text)}
                    if item not in answers:
                        answers.append(item)
                if not answers:
                    reject(qid, "no_valid_answer")
                    continue
                rows.append({"schemaVersion":1,"dataset":"cmrc2018",
                    "articleId":aid,"questionId":qid,"question":question,
                    "context":context,"contextHash":ch,"answers":answers})
    pools = {"development": [], "holdout": []}
    # Connected components prevent exact normalized paragraph duplication across
    # articles, including transitive duplicates. No claim of near-duplicate detection.
    for row in rows:
        group = find(row["articleId"])
        split = "development" if int(digest(seed + ":group:" + group),16)%2 == 0 else "holdout"
        row.update(groupId=group, split=split)
        pools[split].append(row)
    selected = {}
    for split, pool in pools.items():
        pool.sort(key=lambda row: (digest(seed + ":sample:" + row["questionId"]), row["questionId"]))
        if len(pool) < per_split:
            raise ValueError("insufficient eligible rows in " + split)
        selected[split] = pool[:per_split]
    return selected, rejected

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("input", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--seed", default="wenzhi-r5-v1")
    p.add_argument("--per-split", type=int, default=200)
    p.add_argument("--synthetic", action="store_true")
    p.add_argument("--license-review", type=Path)
    args = p.parse_args()
    blob = args.input.read_bytes()
    sha = hashlib.sha256(blob).hexdigest()
    if not args.synthetic:
        if not args.license_review:
            p.error("real data requires documented license review")
        review = json.loads(args.license_review.read_text(encoding="utf-8"))
        if (review.get("approved") is not True or review.get("sha256") != sha
                or not all(isinstance(review.get(k), str) and review[k].strip()
                           for k in ("reviewer", "license", "evidenceUrl"))):
            p.error("review must approve this exact input hash and document authority")
        lock = json.loads(Path(__file__).with_name("sources.lock.json").read_text(encoding="utf-8"))
        git_blob = hashlib.sha1(("blob " + str(len(blob)) + chr(0)).encode() + blob).hexdigest()
        if not any(f["blob"] == git_blob and f["bytes"] == len(blob) for f in lock["files"]):
            p.error("input does not match pinned upstream Git blob")
    else:
        review = None
    splits, rejected = convert(json.loads(blob), args.seed, args.per_split)
    args.output.mkdir(parents=True, exist_ok=False)
    hashes = {}
    for split, rows in splits.items():
        for row in rows:
            row["sourceCommit"] = None if args.synthetic else COMMIT
            row["synthetic"] = args.synthetic
        payload = "".join(json.dumps(row, ensure_ascii=False, sort_keys=True)+"\n" for row in rows)
        path = args.output / (split + ".jsonl")
        path.write_bytes(payload.encode("utf-8"))
        hashes[path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
    manifest = {"schemaVersion":1,"inputSha256":sha,"sourceCommit":None if args.synthetic else COMMIT,
        "synthetic":args.synthetic,"seed":args.seed,"perSplit":args.per_split,
        "outputSha256":hashes,"rejected":rejected,"licenseReview":review,
        "offsetUnit":"Unicode code point; end exclusive"}
    (args.output/"manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, sort_keys=True, indent=2)+"\n",encoding="utf-8")
if __name__ == "__main__":
    main()
