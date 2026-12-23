# -*- coding: utf-8 -*-
"""统计 P1-5 真实任务中的搜索方向与重复拦截。

用法:
    python -X utf8 benchmark/p1_5/analyze_coverage.py [日志路径] [起始时间 ISO]

日志为 JVM 控制台输出（Windows 中文环境 GBK），按 Researcher 线程分组。
"""
import re
import sys
from collections import OrderedDict, defaultdict
from datetime import datetime
from pathlib import Path

THREAD_RE = re.compile(r"\[(?:OrchestraResearch|Mosaic)\]\s+\[([^\]]+)\]")
QUERY_RE = re.compile(r"网络搜索 query 规则：原始\[(.*?)\] → 生效(\d+)条")
REJECT_RE = re.compile(r"重复搜索已拦截 query=(.*?) matched=(.*?) similarity=([0-9.]+)")


def normalize(query: str) -> str:
    return re.sub(r"[^\w一-鿿]+", " ", query.lower()).strip()


def features(query: str):
    normalized = normalize(query)
    if not normalized:
        return set(), set()
    keywords = {token for token in normalized.split() if token}
    compact = normalized.replace(" ", "")
    bigrams = {compact[i:i + 2] for i in range(len(compact) - 1)}
    return keywords, bigrams


def jaccard(left, right):
    if not left or not right:
        return 0.0
    return len(left & right) / len(left | right)


def similarity(left, right):
    lk, lb = features(left)
    rk, rb = features(right)
    return max(jaccard(lk, rk), jaccard(lb, rb))


def main():
    log_path = Path(sys.argv[1] if len(sys.argv) > 1 else "benchmark/p1_4/app_p1_5.log")
    start = sys.argv[2] if len(sys.argv) > 2 else None
    start_dt = datetime.fromisoformat(start) if start else None

    accepted = defaultdict(list)
    rejected = defaultdict(list)
    for line in log_path.read_text(encoding="gbk", errors="replace").splitlines():
        if start_dt is not None:
            match = re.match(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d+)", line)
            if not match or datetime.fromisoformat(match.group(1)) < start_dt:
                continue
        thread_match = THREAD_RE.search(line)
        thread = thread_match.group(1).strip() if thread_match else "unknown"
        query_match = QUERY_RE.search(line)
        if query_match:
            accepted[thread].append(query_match.group(1))
            continue
        reject_match = REJECT_RE.search(line)
        if reject_match:
            rejected[thread].append((reject_match.group(1), reject_match.group(2),
                                     float(reject_match.group(3))))

    total_accepted = sum(len(v) for v in accepted.values())
    total_rejected = sum(len(v) for v in rejected.values())
    total_attempts = total_accepted + total_rejected
    print(f"线程数: {len(set(accepted) | set(rejected))}")
    print(f"搜索尝试: {total_attempts}（放行 {total_accepted} / 拦截 {total_rejected}）")
    if total_attempts:
        print(f"尝试重复率: {total_rejected / total_attempts:.1%}")
    else:
        print("尝试重复率: n/a")

    duplicate_accepted = 0
    for thread, queries in accepted.items():
        for i, query in enumerate(queries):
            if any(similarity(query, prev) >= 0.8 for prev in queries[:i]):
                duplicate_accepted += 1
    print(f"放行后重复数: {duplicate_accepted}（应为 0）")

    print("\n按线程:")
    for thread in sorted(set(accepted) | set(rejected)):
        queries = accepted.get(thread, [])
        rejects = rejected.get(thread, [])
        print(f"- {thread}: 放行 {len(queries)} / 拦截 {len(rejects)}")
        for query in queries:
            print(f"    放行  {query}")
        for query, matched, score in rejects:
            print(f"    拦截  {query}  (命中「{matched}」{score:.2f})")


if __name__ == "__main__":
    main()
