# -*- coding: utf-8 -*-
"""P1-4：对比两次 benchmark_result.json 的总体指标与逐题变化。"""
import json
import sys
from pathlib import Path

STRATEGY = "hybrid"


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def main():
    if len(sys.argv) < 3:
        print("用法: compare_runs.py <before.json> <after.json> [strategy]")
        return
    before, after = load(sys.argv[1]), load(sys.argv[2])
    strategy = sys.argv[3] if len(sys.argv) > 3 else STRATEGY

    print(f"strategy={strategy}")
    print(f"{'metric':<12} {'before':>8} {'after':>8} {'delta':>8}")
    for key in ("recall3", "recall5", "precision3", "mrr5", "ndcg5"):
        b = before["overall"][strategy][key]
        a = after["overall"][strategy][key]
        fmt = (lambda x: f"{x:.1%}") if key.startswith(("recall", "precision")) else (lambda x: f"{x:.3f}")
        print(f"{key:<12} {fmt(b):>8} {fmt(a):>8} {a - b:>+8.3f}")

    print("\n逐题变化（Recall@3 / MRR 有变化的题）：")
    for qid, row in after["per_question"].items():
        b = before["per_question"][qid]["metrics"][strategy]
        a = row["metrics"][strategy]
        if a["recall3"] != b["recall3"] or abs(a["mrr5"] - b["mrr5"]) > 1e-9:
            print(f"  {qid:<4} {row['type']:<8} R@3 {b['recall3']:.0f}->{a['recall3']:.0f}  "
                  f"MRR {b['mrr5']:.2f}->{a['mrr5']:.2f}  NDCG {b['ndcg5']:.2f}->{a['ndcg5']:.2f}")


if __name__ == "__main__":
    main()
