# -*- coding: utf-8 -*-
"""校验 domain 过滤：ai_industry 下 top-5 不出现越域文档。"""
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
BENCH = Path(__file__).resolve().parents[1]
QUESTIONS = json.loads((BENCH / "benchmark_questions.json").read_text(encoding="utf-8"))["questions"]
CHUNKS = json.loads((BENCH / "kb_chunks.json").read_text(encoding="utf-8"))["chunks"]


def load_domains():
    try:
        with urllib.request.urlopen(f"{BASE}/knowledge/imports?size=100", timeout=30) as r:
            records = json.loads(r.read().decode("utf-8"))
        return {rec["fileName"]: rec.get("domain", "") for rec in records
                if rec.get("status", "").upper() == "SUCCESS"}
    except Exception:
        return {"AI_industry_trend_2026.docx": "ai_industry"}


def fetch(qid, question, domain, top_k):
    params = urllib.parse.urlencode({
        "q": question, "strategy": "hybrid", "topK": top_k, "domain": domain})
    with urllib.request.urlopen(f"{BASE}/knowledge/benchmark?{params}", timeout=60) as r:
        return json.loads(r.read().decode("utf-8"))


def main():
    domains = load_domains()
    hash_to_source = {c["file_hash"]: c["source_name"] for c in CHUNKS}
    golden = [q for q in QUESTIONS
              if all(domains.get(hash_to_source.get(k.rsplit("_", 1)[0]), "") == "ai_industry"
                     for k in q["goldChunks"])]
    leaks = []
    for q in QUESTIONS:
        for h in fetch(q["id"], q["question"], "ai_industry", 5):
            source = hash_to_source.get(h["fileHash"])
            if source and domains.get(source) != "ai_industry":
                leaks.append((q["id"], source, domains.get(source)))
    hits_in_golden = 0
    for q in golden:
        keys = [h["chunkKey"] for h in fetch(q["id"], q["question"], "ai_industry", 3)]
        if set(keys) & set(q["goldChunks"]):
            hits_in_golden += 1
    print(f"越域命中: {len(leaks)}")
    for leak in leaks[:10]:
        print("  ", leak)
    print(f"AI 产业单域题 top-3 命中: {hits_in_golden}/{len(golden)}")


if __name__ == "__main__":
    main()
