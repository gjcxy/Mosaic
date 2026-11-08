package com.xtfcg.orchestraresearch.memory.promotion;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 默认候选提取：facts → 语义；任务结果 → 情景；用户明确约束 → 偏好；模型候选原样接管。
 */
@Component
public class DefaultMemoryCandidateExtractor implements MemoryCandidateExtractor {

    @Override
    public List<MemoryCandidate> extract(TaskOutcome outcome, TaskState taskState, SessionState session) {
        var safeOutcome = outcome == null ? new TaskOutcome() : outcome;
        var safeTask = taskState == null ? new TaskState() : taskState;
        var safeSession = session == null ? new SessionState() : session;
        var identity = safeTask.getIdentity();
        var taskId = identity != null && StrUtil.isNotBlank(identity.getTaskId())
                ? identity.getTaskId() : safeSession.getLastTaskId();
        var conversationId = identity != null && StrUtil.isNotBlank(identity.getConversationId())
                ? identity.getConversationId() : safeSession.getConversationId();
        var now = System.currentTimeMillis();
        var result = new ArrayList<MemoryCandidate>();

        var modelCandidates = safe(safeOutcome.getModelCandidates());
        for (int i = 0; i < modelCandidates.size(); i++) {
            var candidate = modelCandidates.get(i);
            if (candidate != null) {
                result.add(normalize(candidate, taskId, conversationId, "model", i, now));
            }
        }

        var factIndex = 0;
        for (var fact : safe(safeTask.getFacts())) {
            if (fact == null || StrUtil.isBlank(fact.getText())) {
                continue;
            }
            result.add(normalize(MemoryCandidate.builder()
                    .candidateId(candidateId(taskId, "fact", factIndex))
                    .type(MemoryType.SEMANTIC)
                    .scope(MemoryScope.CONVERSATION)
                    .memoryKey(fact.getKey())
                    .value(fact.getText())
                    .summary(fact.getText())
                    .confidence(fact.getConfidence())
                    .source(fact.getSource())
                    .evidence(new ArrayList<>(safe(fact.getEvidenceRefs())))
                    .temporary(false)
                    .observedAt(fact.getObservedAt())
                    .build(), taskId, conversationId, "fact", factIndex, now));
            factIndex++;
        }

        if (StrUtil.isNotBlank(safeOutcome.getFinalResult())) {
            result.add(episodic(safeOutcome, safeTask, taskId, conversationId, now));
        }

        var constraintIndex = 0;
        for (var constraint : safe(safeSession.getActiveConstraints())) {
            if (constraint == null || StrUtil.isBlank(constraint.getText())
                    || constraint.getSource() != MemorySource.USER_EXPLICIT) {
                continue;
            }
            result.add(normalize(MemoryCandidate.builder()
                    .candidateId(candidateId(taskId, "constraint", constraintIndex))
                    .type(MemoryType.PREFERENCE)
                    .scope(MemoryScope.CONVERSATION)
                    .memoryKey(constraintKey(constraint, constraintIndex))
                    .value(constraint.getText())
                    .summary(constraint.getText())
                    .confidence(1.0)
                    .source(MemorySource.USER_EXPLICIT)
                    .evidence(new ArrayList<>(safe(constraint.getEvidenceRefs())))
                    .temporary(constraint.isTemporary())
                    .observedAt(constraint.getObservedAt())
                    .build(), taskId, conversationId, "constraint", constraintIndex, now));
            constraintIndex++;
        }
        return result;
    }

    private static MemoryCandidate episodic(TaskOutcome outcome, TaskState taskState,
                                            String taskId, String conversationId, long now) {
        var evidence = new ArrayList<>(safe(outcome.getArtifactRefs()));
        if (evidence.isEmpty()) {
            evidence.add(EvidenceRef.builder()
                    .kind(EvidenceKind.REPORT)
                    .ref(StrUtil.blankToDefault(taskId, "task"))
                    .quote(StrUtil.maxLength(StrUtil.nullToEmpty(taskState.getGoal()), 200))
                    .observedAt(now)
                    .build());
        }
        return normalize(MemoryCandidate.builder()
                .candidateId(candidateId(taskId, "episode", 0))
                .type(MemoryType.EPISODIC)
                .scope(MemoryScope.CONVERSATION)
                .memoryKey(null)
                .value(null)
                .summary(outcome.getFinalResult())
                .confidence(1.0)
                .source(MemorySource.REPORT_ARTIFACT)
                .evidence(evidence)
                .temporary(false)
                .observedAt(now)
                .build(), taskId, conversationId, "episode", 0, now);
    }

    private static MemoryCandidate normalize(MemoryCandidate source, String taskId, String conversationId,
                                             String prefix, int index, long now) {
        return MemoryCandidate.builder()
                .candidateId(StrUtil.blankToDefault(source.getCandidateId(),
                        candidateId(taskId, prefix, index)))
                .type(source.getType())
                .scope(source.getScope())
                .ownerKey(resolveOwnerKey(source, conversationId))
                .memoryKey(source.getMemoryKey())
                .value(source.getValue())
                .summary(source.getSummary())
                .confidence(source.getConfidence())
                .source(source.getSource())
                .evidence(new ArrayList<>(safe(source.getEvidence())))
                .temporary(source.isTemporary())
                .observedAt(source.getObservedAt() > 0 ? source.getObservedAt() : now)
                .originTaskId(StrUtil.blankToDefault(source.getOriginTaskId(), taskId))
                .originConversationId(StrUtil.blankToDefault(
                        source.getOriginConversationId(), conversationId))
                .build();
    }

    private static String resolveOwnerKey(MemoryCandidate source, String conversationId) {
        if (source.getScope() == null) {
            return source.getOwnerKey();
        }
        return switch (source.getScope()) {
            case CONVERSATION -> conversationId;
            case GLOBAL -> source.getType() == MemoryType.PREFERENCE
                    ? StrUtil.blankToDefault(conversationId, "default-owner")
                    : "global";
            case PROJECT -> source.getOwnerKey();
        };
    }

    private static String constraintKey(TaskState.Constraint constraint, int index) {
        return "constraint:" + (StrUtil.isNotBlank(constraint.getId())
                ? constraint.getId() : String.valueOf(index));
    }

    private static String candidateId(String taskId, String prefix, int index) {
        return StrUtil.blankToDefault(taskId, "task") + ":" + prefix + ":" + index;
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
