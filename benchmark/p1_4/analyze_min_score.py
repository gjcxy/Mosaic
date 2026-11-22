# -*- coding: utf-8 -*-
"""P1-4：分析 52 题的向量相似度分布，评估 vector-min-score 候选阈值。"""
import json
import statistics
import sys
import urllib.parse
import urllib.request
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
QUESTIONS = json.loads((Path(__file__).resolve().parents[1] / "benchmark_questions.json")
                       .read_text(encoding="utf-8"))["questions"]
THRESHOLDS = [0.0, 0.5, 0.55, 0.6, 0.65, 0.7, 0.75, 0.8]


def fetch(query):
    params = urllib.parse.urlencode({"q": query, "strategy": "vector", "topK": 20})
    with urllib.request.urlopen(f"{BASE}/knowledge/benchmark?{params}", timeout=60) as r:
        return json.loads(r.read().decode("utf-8"))


def pct(values, p):
    if not values:
        return float("nan")
    values = sorted(values)
    idx = min(len(values) - 1, max(0, int(round((len(values) - 1) * p))))
    return values[idx]


def main():
    gold_scores, non_gold_scores = [], []
    per_q = {}
    for q in QUESTIONS:
        gold = set(q["goldChunks"])
        hits = fetch(q["question"])
        gs = [h["score"] for h in hits if h["chunkKey"] in gold]
        ns = [h["score"] for h in hits if h["chunkKey"] not in gold]
        gold_scores.extend(gs)
        non_gold_scores.extend(ns)
        per_q[q["id"]] = {"gold": gs, "nonGold": ns}

    print(f"questions={len(QUESTIONS)} gold_hits={len(gold_scores)} non_gold_hits={len(non_gold_scores)}")
    for label, xs in (("gold", gold_scores), ("non-gold", non_gold_scores)):
        if xs:
            print(f"{label:<9} min={min(xs):.3f} p10={pct(xs, .10):.3f} p25={pct(xs, .25):.3f} "
                  f"median={statistics.median(xs):.3f} p75={pct(xs, .75):.3f} max={max(xs):.3f}")

    print("\n阈值  保留gold块  保留非gold块  完全丢失gold的题数")
    for t in THRESHOLDS:
        kg = sum(1 for x in gold_scores if x >= t)
        kn = sum(1 for x in non_gold_scores if x >= t)
        lost = sum(1 for v in per_q.values() if not any(s >= t for s in v["gold"]))
        print(f"{t:<5.2f} {kg:>9}/{len(gold_scores):<3} {kn:>10}/{len(non_gold_scores):<3} {lost:>10}")

    print("\n各题 gold 最高分最低的 10 题：")
    worst = sorted(per_q.items(), key=lambda kv: max(kv[1]["gold"], default=-1))[:10]
    for qid, v in worst:
        best = max(v["gold"], default=-1)
        print(f"  {qid:<4} gold_max={best:.3f} gold={[round(x,3) for x in v['gold']]}")

    out = Path(__file__).resolve().parent / "min_score_distribution.json"
    out.write_text(json.dumps({"thresholds": THRESHOLDS, "perQuestion": per_q},
                              ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n明细 -> {out}")


if __name__ == "__main__":
    main()
