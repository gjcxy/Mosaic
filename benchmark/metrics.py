# -*- coding: utf-8 -*-
"""检索指标：Recall@k、Precision@k、MRR@k。ranked/gold 均为 chunkKey 或文档 hash 列表/集合。"""


def recall_at(ranked, gold, k):
    return 1.0 if any(item in gold for item in ranked[:k]) else 0.0


def precision_at(ranked, gold, k):
    if k <= 0:
        return 0.0
    return sum(1 for item in ranked[:k] if item in gold) / k


def mrr_at(ranked, gold, k):
    for rank, item in enumerate(ranked[:k], 1):
        if item in gold:
            return 1.0 / rank
    return 0.0


def mean(values):
    return sum(values) / len(values) if values else 0.0
