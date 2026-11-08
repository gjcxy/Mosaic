package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;

/**
 * 语义记忆冲突裁决：来源可信度 → 置信度 → 观察时间 → 保留当前值；纯函数，不调用 LLM。
 */
public final class SemanticConflictResolver {

    private SemanticConflictResolver() {
    }

    public static Resolution resolve(MemoryRecord current, MemoryCandidate candidate) {
        if (current == null) {
            return new Resolution(true, "无当前值");
        }
        var candidateRank = rank(candidate.getSource());
        var currentRank = rank(current.getSource());
        if (candidateRank != currentRank) {
            return candidateRank > currentRank
                    ? new Resolution(true, "来源可信度更高")
                    : new Resolution(false, "来源可信度低于当前值");
        }
        var byConfidence = Double.compare(candidate.getConfidence(), current.getConfidence());
        if (byConfidence != 0) {
            return byConfidence > 0
                    ? new Resolution(true, "置信度更高")
                    : new Resolution(false, "置信度低于当前值");
        }
        if (candidate.getObservedAt() != current.getValidFrom()) {
            return candidate.getObservedAt() > current.getValidFrom()
                    ? new Resolution(true, "观察时间更新")
                    : new Resolution(false, "观察时间早于当前值");
        }
        return new Resolution(false, "来源、置信度、观察时间均不占优，保留当前值");
    }

    private static int rank(MemorySource source) {
        return source == null ? 0 : source.rank();
    }

    public record Resolution(boolean candidateWins, String reason) {
    }
}
