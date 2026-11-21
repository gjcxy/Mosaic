# -*- coding: utf-8 -*-
"""按字符 3-gram 覆盖率把旧 goldChunks 映射到新分块。"""
import argparse
import json
import re
from pathlib import Path

MIN_COVERAGE = 0.03
MAX_CHUNKS = 3
LOW_CONFIDENCE = 0.50


def normalize(text):
    return re.sub(r"\s+", "", text or "")


def char_ngrams(text, n=3):
    text = normalize(text)
    if len(text) < n:
        return {text} if text else set()
    return {text[i:i + n] for i in range(len(text) - n + 1)}


def coverage(old_text, new_text):
    old = char_ngrams(old_text)
    if not old:
        return 0.0
    return len(old & char_ngrams(new_text)) / len(old)


def map_gold_chunks(old_chunks, new_chunks):
    """把一组旧 gold 块映射到同文档的新块；返回 (chunkKey 列表, 明细)。"""
    new_by_source = {}
    for chunk in new_chunks:
        new_by_source.setdefault(chunk["source_name"], []).append(chunk)
    mapped = []
    details = []
    for old in old_chunks:
        candidates = [(coverage(old["content"], c["content"]), c)
                      for c in new_by_source.get(old["source_name"], [])]
        candidates.sort(key=lambda item: item[0], reverse=True)
        best = candidates[0][0] if candidates else 0.0
        # 取覆盖率 >=3% 的前 3 块：旧块被拆分时，答案所在的小块也保留
        selected = [c["chunkKey"] for cov, c in candidates if cov >= MIN_COVERAGE][:MAX_CHUNKS]
        if not selected and candidates:
            selected = [candidates[0][1]["chunkKey"]]
        mapped.extend(selected)
        details.append({
            "old": old["chunkKey"],
            "new": selected,
            "best_coverage": round(best, 3),
            "low_confidence": best < LOW_CONFIDENCE,
        })
    return list(dict.fromkeys(mapped)), details


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--old", required=True)
    parser.add_argument("--new", required=True)
    parser.add_argument("--questions", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--report", required=True)
    args = parser.parse_args()

    old_chunks = json.loads(Path(args.old).read_text(encoding="utf-8"))["chunks"]
    new_chunks = json.loads(Path(args.new).read_text(encoding="utf-8"))["chunks"]
    questions_doc = json.loads(Path(args.questions).read_text(encoding="utf-8"))

    old_by_key = {c["chunkKey"]: c for c in old_chunks}
    new_by_key = {c["chunkKey"]: c for c in new_chunks}
    report = {"questions": {}, "low_confidence": []}
    for question in questions_doc["questions"]:
        old_gold = [old_by_key[k] for k in question["goldChunks"] if k in old_by_key]
        mapped, details = map_gold_chunks(old_gold, new_chunks)
        mapped = [k for k in mapped
                  if k in new_by_key and new_by_key[k]["source_name"] in question["gold"]]
        if not mapped:
            raise SystemExit(f"{question['id']} 映射后没有 goldChunks")
        question["goldChunks"] = mapped
        report["questions"][question["id"]] = details
        for detail in details:
            if detail["low_confidence"]:
                report["low_confidence"].append({"id": question["id"], **detail})

    Path(args.out).write_text(json.dumps(questions_doc, ensure_ascii=False, indent=2), encoding="utf-8")
    Path(args.report).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"已写入 {args.out}；低置信映射 {len(report['low_confidence'])} 条，见 {args.report}")


if __name__ == "__main__":
    main()
