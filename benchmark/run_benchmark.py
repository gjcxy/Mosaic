# -*- coding: utf-8 -*-
"""检索层评测：hybrid/vector/es × 题库 → Recall/Precision/MRR，分题型与难例。"""
import json
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

from metrics import mrr_at, ndcg_at, precision_at, recall_at, mean

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
TOP_K = int(sys.argv[2]) if len(sys.argv) > 2 else 5
STRATEGIES = ["hybrid", "rewrite", "vector", "es"]
BENCH_DIR = Path(__file__).resolve().parent
QUESTIONS = json.loads((BENCH_DIR / "benchmark_questions.json").read_text(encoding="utf-8"))
TYPE_LABELS = QUESTIONS["_meta"]["types"]
HARD_LABELS = QUESTIONS["_meta"]["hard_cases"]


def http_get_json(path, params, retries=3):
    url = f"{BASE}{path}?{urllib.parse.urlencode(params)}"
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(url, timeout=60) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except Exception:
            if attempt == retries - 1:
                raise
            time.sleep(1.5 * (attempt + 1))


def fetch_file_hash_map():
    mapping = {}
    for rec in http_get_json("/knowledge/imports", {"size": 100}):
        if rec.get("status", "").upper() == "SUCCESS":
            mapping[rec["fileName"]] = rec["fileHash"]
    return mapping


def fetch_hits(strategy, query, top_k):
    return http_get_json("/knowledge/benchmark",
                         {"q": query, "strategy": strategy, "topK": top_k})


def metrics_for(qid, strategy, results):
    hits = results[qid][strategy]
    keys = [h["chunkKey"] for h in hits]
    gold = set(results[qid]["goldChunks"])
    return {
        "recall3": recall_at(keys, gold, 3),
        "recall5": recall_at(keys, gold, TOP_K),
        "precision3": precision_at(keys, gold, 3),
        "mrr5": mrr_at(keys, gold, 5),
        "ndcg5": ndcg_at(keys, gold, 5),
    }


def aggregate(qids, strategy, results):
    rows = [metrics_for(q, strategy, results) for q in qids]
    return {k: mean([r[k] for r in rows])
            for k in ("recall3", "recall5", "precision3", "mrr5", "ndcg5")}


def fmt(value):
    return f"{value:.1%}"


def main():
    file_map = fetch_file_hash_map()
    missing = [d for d in QUESTIONS["_meta"]["docs"] if d not in file_map]
    if missing:
        print(f"[WARN] gold 文档未导入: {missing}")
        sys.exit(1)

    results = {}
    for q in QUESTIONS["questions"]:
        qid = q["id"]
        results[qid] = {"goldChunks": q["goldChunks"]}
        for s in STRATEGIES:
            results[qid][s] = fetch_hits(s, q["question"], TOP_K)
        print(f"  done {qid} {q['type']:<8} {q['question'][:24]}...", flush=True)

    qids = [q["id"] for q in QUESTIONS["questions"]]
    all_metrics = {s: aggregate(qids, s, results) for s in STRATEGIES}

    by_type = {}
    for t in TYPE_LABELS:
        tq = [q["id"] for q in QUESTIONS["questions"] if q["type"] == t]
        by_type[t] = {s: aggregate(tq, s, results) for s in STRATEGIES}

    by_hard = {}
    for h in HARD_LABELS:
        hq = [q["id"] for q in QUESTIONS["questions"] if h in (q.get("hardCase") or [])]
        by_hard[h] = {s: aggregate(hq, s, results) for s in STRATEGIES}

    not_all_hit = 0
    for q in QUESTIONS["questions"]:
        hit_flags = [metrics_for(q["id"], s, results)["recall3"] for s in STRATEGIES]
        if not all(hit_flags):
            not_all_hit += 1

    lines = []
    lines.append(f"# 检索层评测结果（{len(qids)} 题 × {len(STRATEGIES)} 策略，top-{TOP_K}）\n")
    lines.append("## 总体（块级 gold）\n")
    lines.append("| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 | NDCG@5 |")
    lines.append("|---|---:|---:|---:|---:|---:|")
    for s in STRATEGIES:
        m = all_metrics[s]
        lines.append(f"| {s} | {fmt(m['recall3'])} | {fmt(m['recall5'])} | "
                     f"{fmt(m['precision3'])} | {m['mrr5']:.3f} | {m['ndcg5']:.3f} |")
    lines.append("")
    lines.append("## 分题型 Recall@3 / Precision@3 / MRR@5 / NDCG@5\n")
    lines.append("| 题型 | " + " | ".join(STRATEGIES) + " |")
    lines.append("|---" * len(STRATEGIES) + "|")
    for t in TYPE_LABELS:
        cells = [f"{fmt(by_type[t][s]['recall3'])} / {fmt(by_type[t][s]['precision3'])} / "
                 f"{by_type[t][s]['mrr5']:.3f} / {by_type[t][s]['ndcg5']:.3f}" for s in STRATEGIES]
        lines.append(f"| {t} | " + " | ".join(cells) + " |")
    lines.append("")
    lines.append("## 分难例 Recall@3 / Precision@3 / MRR@5 / NDCG@5\n")
    lines.append("| 难例 | " + " | ".join(STRATEGIES) + " |")
    lines.append("|---" * len(STRATEGIES) + "|")
    for h in HARD_LABELS:
        cells = [f"{fmt(by_hard[h][s]['recall3'])} / {fmt(by_hard[h][s]['precision3'])} / "
                 f"{by_hard[h][s]['mrr5']:.3f} / {by_hard[h][s]['ndcg5']:.3f}" for s in STRATEGIES]
        lines.append(f"| {h} | " + " | ".join(cells) + " |")
    lines.append("")
    lines.append("## 逐题明细（√=Recall@3 块级命中，k5=仅 top-5 命中，×=未命中）\n")
    lines.append("| 题号 | 题型 | 难例 | 题目 | " + " | ".join(STRATEGIES) + " |")
    lines.append("|---|---|---|---|" + "---|" * len(STRATEGIES))
    for q in QUESTIONS["questions"]:
        cells = []
        for s in STRATEGIES:
            m = metrics_for(q["id"], s, results)
            mark = "√" if m["recall3"] else ("k5" if m["recall5"] else "×")
            cells.append(f"{mark} P={m['precision3']:.2f} MRR={m['mrr5']:.2f}")
        hard = ",".join(q.get("hardCase") or []) or "-"
        lines.append(f"| {q['id']} | {q['type']} | {hard} | {q['question'][:30]} | "
                     + " | ".join(cells) + " |")
    lines.append("")
    lines.append(f"非全策略命中题（至少一个策略未 Recall@3 命中）：**{not_all_hit}** 道")

    (BENCH_DIR / "benchmark_result.md").write_text("\n".join(lines), encoding="utf-8")
    snapshot = {
        "meta": {
            "questions": len(qids),
            "top_k": TOP_K,
            "strategies": STRATEGIES,
            "kb": file_map,
            "not_all_hit_questions": not_all_hit,
        },
        "overall": all_metrics,
        "by_type": by_type,
        "by_hard_case": by_hard,
        "per_question": {
            q["id"]: {
                "type": q["type"],
                "hardCase": q.get("hardCase") or [],
                "goldChunks": q["goldChunks"],
                "hits": {s: [h["chunkKey"] for h in results[q["id"]][s]] for s in STRATEGIES},
                "metrics": {s: metrics_for(q["id"], s, results) for s in STRATEGIES},
            } for q in QUESTIONS["questions"]
        },
    }
    (BENCH_DIR / "benchmark_result.json").write_text(
        json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n已写入 benchmark_result.md / benchmark_result.json")
    print(f"not-all-hit={not_all_hit}")
    for s in STRATEGIES:
        m = all_metrics[s]
        print(f"{s:<8} Recall@3={fmt(m['recall3'])} Precision@3={fmt(m['precision3'])} "
              f"MRR@5={m['mrr5']:.3f} NDCG@5={m['ndcg5']:.3f}")


if __name__ == "__main__":
    main()
