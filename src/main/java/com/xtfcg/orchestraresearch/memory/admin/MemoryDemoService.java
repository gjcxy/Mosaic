package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditChange;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.longterm.AuditEntries;
import com.xtfcg.orchestraresearch.memory.longterm.SemanticConflictResolver;
import com.xtfcg.orchestraresearch.memory.promotion.AdmissionService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 记忆演示：合并 / 准入 / 冲突裁决全部走纯规则，不写库、不调用 LLM，结果可重复。
 */
@Service
public class MemoryDemoService {

    private final WorkingMemoryMerger merger;
    private final AdmissionService admissionService;

    public MemoryDemoService(WorkingMemoryMerger merger, AdmissionService admissionService) {
        this.merger = merger;
        this.admissionService = admissionService;
    }

    public WorkingMemoryMergeResult merge(List<GroupPartition> partitions) {
        return merger.merge(partitions);
    }

    public PromotionResult promote(List<MemoryCandidate> candidates, SessionState session) {
        var safeSession = session == null ? SessionState.builder().build() : session;
        var items = new ArrayList<PromotionResult.PromotionItem>();
        for (var candidate : candidates == null ? List.<MemoryCandidate>of() : candidates) {
            if (candidate == null) {
                continue;
            }
            items.add(PromotionResult.PromotionItem.builder()
                    .candidate(candidate)
                    .decision(admissionService.evaluate(candidate, safeSession))
                    .build());
        }
        return PromotionResult.builder().items(items).build();
    }

    public ConflictDemoResult conflict(MemoryRecord current, MemoryCandidate candidate) {
        if (candidate == null) {
            return new ConflictDemoResult(false, "候选为空", null, false);
        }
        var resolution = SemanticConflictResolver.resolve(current, candidate);
        var action = current == null
                ? AuditAction.INSERT
                : resolution.candidateWins() ? AuditAction.UPDATE : AuditAction.REJECT;
        var audit = AuditEntries.fromCandidate(candidate, action,
                new AuditChange(current == null ? null : current.getId(),
                        current == null ? null : current.getValue(),
                        StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()),
                        resolution.reason(), "demo"));
        return new ConflictDemoResult(resolution.candidateWins(), resolution.reason(), audit, false);
    }

    public record ConflictDemoResult(boolean candidateWins,
                                     String reason,
                                     AuditEntry auditEntry,
                                     boolean persisted) {
    }
}
