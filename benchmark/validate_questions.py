# -*- coding: utf-8 -*-
"""题库校验：题量、题型、难例、gold 文档与 chunkGold 格式/归属。"""
import json
import re
import sys
from pathlib import Path

BENCH = Path(__file__).resolve().parent
QUESTIONS = json.loads((BENCH / "benchmark_questions.json").read_text(encoding="utf-8"))
CHUNKS = json.loads((BENCH / "kb_chunks.json").read_text(encoding="utf-8"))
CHUNK_KEYS = {c["chunkKey"]: c["source_name"] for c in CHUNKS["chunks"]}
CHUNK_KEY_RE = re.compile(r"^[0-9a-f]{64}_\d+$")


def fail(msg):
    print("[FAIL]", msg)
    sys.exit(1)


def main():
    qs = QUESTIONS["questions"]
    meta = QUESTIONS["_meta"]
    types = set(meta["types"])
    hard_cases = set(meta["hard_cases"])
    docs = set(meta["docs"])

    if not 80 <= len(qs) <= 120:
        fail(f"题量 {len(qs)} 不在 80-120")
    ids = [q["id"] for q in qs]
    if len(ids) != len(set(ids)):
        fail("题目 id 重复")

    type_counts = {t: 0 for t in types}
    hard_counts = {h: 0 for h in hard_cases}
    for q in qs:
        if not q.get("question"):
            fail(f"{q['id']} 缺 question")
        if q.get("type") not in types:
            fail(f"{q['id']} 未知题型 {q.get('type')}")
        type_counts[q["type"]] += 1
        gold = q.get("gold") or []
        if not gold or not set(gold) <= docs:
            fail(f"{q['id']} gold 文档非法: {gold}")
        chunks = q.get("goldChunks") or []
        if not chunks:
            fail(f"{q['id']} 缺 goldChunks")
        for ck in chunks:
            if not CHUNK_KEY_RE.match(ck):
                fail(f"{q['id']} chunkKey 格式非法: {ck}")
            if ck not in CHUNK_KEYS:
                fail(f"{q['id']} chunkKey 不在知识库快照: {ck}")
            if CHUNK_KEYS[ck] not in gold:
                fail(f"{q['id']} chunkKey {ck} 的文档不在 gold")
        for h in q.get("hardCase") or []:
            if h not in hard_cases:
                fail(f"{q['id']} 未知 hardCase {h}")
            hard_counts[h] += 1

    for t, n in type_counts.items():
        if n < 10:
            fail(f"题型 {t} 只有 {n} 题（需 >=10）")
    for h, n in hard_counts.items():
        if n < 5:
            fail(f"难例 {h} 只有 {n} 题（需 >=5）")

    print(f"OK questions={len(qs)} types={type_counts} hard_cases={hard_counts}")


if __name__ == "__main__":
    main()
