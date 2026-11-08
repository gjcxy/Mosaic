package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 召回排序：相似度 → 置信度 → 更新时间 → id；全序保证结果可复现。
 */
public final class RecallRanker {

    private RecallRanker() {
    }

    public static List<RecallHit> rank(List<RecallHit> hits, int limit) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        var sorted = new ArrayList<>(hits);
        sorted.sort(Comparator
                .comparingDouble(RecallHit::getScore).reversed()
                .thenComparing(Comparator.comparingDouble(RecallHit::getConfidence).reversed())
                .thenComparing(Comparator.comparingLong(RecallHit::getUpdatedAt).reversed())
                .thenComparing(Comparator.comparingLong(RecallHit::getId).reversed()));
        if (limit <= 0 || sorted.size() <= limit) {
            return sorted;
        }
        return new ArrayList<>(sorted.subList(0, limit));
    }
}
