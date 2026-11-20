# -*- coding: utf-8 -*-
"""P0-2 延迟测量：逐题调用 hybrid 检索，统计毫秒 P50/P95。用法：python measure_latency.py <tag>"""
import json
import math
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

BASE = "http://localhost:8090"
BENCH_DIR = Path(__file__).resolve().parent.parent
OUT_DIR = Path(__file__).resolve().parent
TAG = sys.argv[1] if len(sys.argv) > 1 else "run"
QUESTIONS = json.loads((BENCH_DIR / "benchmark_questions.json").read_text(encoding="utf-8"))


def call(query, top_k=5):
    url = f"{BASE}/knowledge/benchmark?{urllib.parse.urlencode({'q': query, 'strategy': 'hybrid', 'topK': top_k})}"
    start = time.perf_counter()
    with urllib.request.urlopen(url, timeout=60) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return (time.perf_counter() - start) * 1000, len(data)


def percentile(values, p):
    """最近秩法：ceil(p/100 * n) - 1。"""
    ordered = sorted(values)
    if not ordered:
        return 0.0
    idx = min(len(ordered) - 1, max(0, math.ceil(p / 100 * len(ordered)) - 1))
    return ordered[idx]


def main():
    # 预热：排除首次调用的连接/类加载开销
    for q in QUESTIONS["questions"][:3]:
        call(q["question"])

    samples = []
    for q in QUESTIONS["questions"]:
        elapsed, hits = call(q["question"])
        samples.append({"id": q["id"], "ms": round(elapsed, 1), "hits": hits})

    values = [s["ms"] for s in samples]
    summary = {
        "tag": TAG,
        "count": len(values),
        "min_ms": round(min(values), 1),
        "mean_ms": round(sum(values) / len(values), 1),
        "p50_ms": round(percentile(values, 50), 1),
        "p95_ms": round(percentile(values, 95), 1),
        "max_ms": round(max(values), 1),
    }
    (OUT_DIR / f"latency_{TAG}.json").write_text(
        json.dumps({"summary": summary, "samples": samples}, ensure_ascii=False, indent=2),
        encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    main()
