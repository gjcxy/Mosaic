# -*- coding: utf-8 -*-
"""P0-3 噪声率初判：给 20 条 query 的规则前/后 top-5 打 √/×，计算噪声率。

标注口径：√ = 结果直接对应 query 意图、可为该 query 提供信息；
× = 无关、仅边缘相关、导航页/公司卡片、或年份/范围明显不符。
本文件标注为 AI 初判，待人工复核；复核时只需改 LABELS_* 中的 1/0。
"""
import json
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parent
TOP_N = 5

# 顺序与 replay_results.json 中 rawResults 一致
LABELS_RAW = {
    "Q01": "11111", "Q02": "11010", "Q03": "11111", "Q04": "11111",
    "Q05": "11101", "Q06": "10100", "Q07": "11111", "Q08": "11111",
    "Q09": "11111", "Q10": "11111", "Q11": "10100", "Q12": "11111",
    "Q13": "11111", "Q14": "11111", "Q15": "11011", "Q16": "11111",
    "Q17": "11100", "Q18": "10011", "Q19": "11111", "Q20": "11110",
}
# 串行合并（已提交 d31b417 的行为），顺序与 replay_results.json 中 normalizedMerged 一致
LABELS_SERIAL = {
    "Q01": "11111", "Q02": "11010", "Q03": "11111", "Q04": "11111",
    "Q05": "11110", "Q06": "11010", "Q07": "11111", "Q08": "11111",
    "Q09": "11111", "Q10": "11111", "Q11": "10100", "Q12": "11111",
    "Q13": "10111", "Q14": "11111", "Q15": "11011", "Q16": "11111",
    "Q17": "00000", "Q18": "11110", "Q19": "11110", "Q20": "11111",
}
# 轮转合并（当前工作区）的 normalized top-5 顺序
LABELS_ROUND_ROBIN = {
    "Q01": "11111", "Q02": "11010", "Q03": "11111", "Q04": "11111",
    "Q05": "11111", "Q06": "11010", "Q07": "11111", "Q08": "11111",
    "Q09": "11111", "Q10": "11111", "Q11": "10100", "Q12": "11111",
    "Q13": "10011", "Q14": "11111", "Q15": "11011", "Q16": "11111",
    "Q17": "00000", "Q18": "11111", "Q19": "11111", "Q20": "11111",
}


def merge_round_robin(calls):
    merged, seen = [], set()
    result_lists = [call.get("results") or [] for call in calls]
    max_size = max((len(results) for results in result_lists), default=0)
    for rank in range(max_size):
        for results in result_lists:
            if rank >= len(results):
                continue
            result = results[rank]
            key = result["url"] or result["title"]
            if key in seen:
                continue
            seen.add(key)
            merged.append(result)
            if len(merged) >= TOP_N:
                return merged
    return merged


def noise_rate(labels):
    total = len(labels)
    noise = sum(1 for label in labels if label == "0")
    return noise, total, (noise / total if total else 0.0)


def fmt_table(results, labels):
    if not results:
        return "_无结果_\n"
    lines = ["| # | 相关 | 标题 | URL |", "|---|---|---|---|"]
    for i, result in enumerate(results):
        title = result.get("title", "").replace("|", "/")
        url = result.get("url", "").replace("|", "/")
        related = "√" if labels[i] == "1" else "×"
        lines.append(f"| {i + 1} | {related} | {title} | {url} |")
    return "\n".join(lines) + "\n"


def main():
    data = json.loads((OUT_DIR / "replay_results.json").read_text(encoding="utf-8"))
    rows = []
    table_rows = []
    details = []
    totals = {"raw": 0, "serial": 0, "rr": 0, "n": 0}
    for detail in data["samples"]:
        qid = detail["id"]
        raw_results = detail["rawResults"]
        serial_results = detail["normalizedMerged"]
        rr_results = merge_round_robin(detail["normalizedCalls"])

        raw_labels = LABELS_RAW[qid]
        serial_labels = LABELS_SERIAL[qid]
        rr_labels = LABELS_ROUND_ROBIN[qid]
        assert len(raw_labels) == len(raw_results), (qid, "raw", len(raw_labels), len(raw_results))
        assert len(serial_labels) == len(serial_results), (qid, "serial", len(serial_labels), len(serial_results))
        assert len(rr_labels) == len(rr_results), (qid, "rr", len(rr_labels), len(rr_results))

        raw = noise_rate(raw_labels)
        serial = noise_rate(serial_labels)
        rr = noise_rate(rr_labels)
        totals["raw"] += raw[0]
        totals["serial"] += serial[0]
        totals["rr"] += rr[0]
        totals["n"] += raw[1]
        rows.append({"id": qid, "rawWords": detail["rawWords"], "effective": len(detail["effective"]),
                     "rawNoise": raw[0], "serialNoise": serial[0], "rrNoise": rr[0], "total": raw[1]})
        table_rows.append(f"| {qid} | {detail['rawWords']} | {len(detail['effective'])} | "
                          f"{raw[0]}/{raw[1]} | {serial[0]}/{serial[1]} | {rr[0]}/{rr[1]} |")

        details.append(f"\n## {qid}（原始 {detail['rawWords']} 词 → 生效 {len(detail['effective'])} 条）\n")
        details.append(f"- 原始 query: `{detail['raw']}`")
        details.append(f"- 生效 query: " + "；".join(f"`{q}`" for q in detail["effective"]))
        details.append("\n**规则前（串行 top-5）**\n")
        details.append(fmt_table(raw_results, raw_labels))
        details.append("**规则后（轮转合并 top-5）**\n")
        details.append(fmt_table(rr_results, rr_labels))

    total = totals["n"]
    summary = {
        "mode": "AI initial assessment (pending human review)",
        "queries": total,
        "raw": {"noise": totals["raw"], "rate": round(totals["raw"] / total, 3)},
        "serialMerge": {"noise": totals["serial"], "rate": round(totals["serial"] / total, 3)},
        "roundRobinMerge": {"noise": totals["rr"], "rate": round(totals["rr"] / total, 3)},
        "perQuery": rows,
    }
    review = [
        "# P0-3 噪声率初判表（20 条 P0-0 query）\n",
        "> √ = 结果直接对应 query 意图；× = 无关/边缘相关/导航页/范围不符。",
        "> 标注为 AI 初判，待人工复核；原始/规则后 top-5 均附完整 URL。\n",
        f"**总体**：规则前 {totals['raw']}/{total}（{totals['raw'] / total:.1%}），"
        f"串行合并 {totals['serial']}/{total}（{totals['serial'] / total:.1%}），"
        f"轮转合并 {totals['rr']}/{total}（{totals['rr'] / total:.1%}）。\n",
        "| 题号 | 原始词数 | 生效条数 | 规则前噪声 | 串行合并噪声 | 轮转合并噪声 |",
        "|---|---:|---:|---:|---:|---:|",
        *table_rows,
        *details,
    ]
    (OUT_DIR / "noise_review.md").write_text("\n".join(review), encoding="utf-8")
    (OUT_DIR / "noise_labels.json").write_text(
        json.dumps({"labelsRaw": LABELS_RAW, "labelsSerial": LABELS_SERIAL,
                    "labelsRoundRobin": LABELS_ROUND_ROBIN, **summary},
                   ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary["raw"], ensure_ascii=False))
    print(json.dumps(summary["serialMerge"], ensure_ascii=False))
    print(json.dumps(summary["roundRobinMerge"], ensure_ascii=False))
    print("\n".join(f"{r['id']} raw={r['rawNoise']} serial={r['serialNoise']} rr={r['rrNoise']}"
                    for r in rows))


if __name__ == "__main__":
    main()
