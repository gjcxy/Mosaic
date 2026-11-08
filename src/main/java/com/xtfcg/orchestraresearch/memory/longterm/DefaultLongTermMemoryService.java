package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditChange;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryKey;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteResult;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 长期记忆默认实现：只接收已准入候选；语义冲突按纯规则裁决；写入与审计由 Store 事务保证。
 */
@Slf4j
@Service
public class DefaultLongTermMemoryService implements LongTermMemoryService {

    private static final int DEFAULT_RECALL_MAX_CHARS = 4000;

    private final LongTermMemoryStore store;
    private final MemoryEmbeddingPort embeddingPort;
    private final LongTermMemoryProperties props;

    public DefaultLongTermMemoryService(LongTermMemoryStore store,
                                        MemoryEmbeddingPort embeddingPort,
                                        LongTermMemoryProperties props) {
        this.store = store;
        this.embeddingPort = embeddingPort;
        this.props = props;
    }

    @Override
    public WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision) {
        if (!props.isEnabled()) {
            return policy("长期记忆未启用");
        }
        if (candidate == null || decision == null || !decision.isAccepted()) {
            return policy("未准入候选不得写入");
        }
        if (candidate.getType() == null) {
            return policy("记忆类型为空");
        }
        if (candidate.getType() == MemoryType.PREFERENCE) {
            return policy("偏好候选请使用 PreferenceService");
        }
        if (candidate.getScope() == null) {
            return policy("记忆作用域为空");
        }
        if (candidate.getScope() == MemoryScope.PROJECT) {
            return policy("PROJECT 作用域暂未支持");
        }
        try {
            return switch (candidate.getType()) {
                case SEMANTIC -> applySemantic(candidate);
                case EPISODIC -> applyEpisodic(candidate);
                case PREFERENCE -> policy("偏好候选请使用 PreferenceService");
            };
        } catch (DuplicateKeyException e) {
            auditRejection(candidate, rejected("并发写入冲突，已有同键记录"));
            return WriteResult.builder()
                    .outcome(WriteOutcome.REJECTED_CONFLICT)
                    .reason("并发写入冲突，已有同键记录")
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆写入失败（不影响主任务）: {}", e.getMessage());
            return failed("写入失败: " + e.getMessage());
        }
    }

    @Override
    public Long auditRejection(MemoryCandidate candidate, AdmissionDecision decision) {
        if (candidate == null || decision == null || decision.isAccepted()) {
            return null;
        }
        try {
            var audit = AuditEntries.fromCandidate(candidate, AuditAction.REJECT,
                    AuditChange.reject(null, null,
                            StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()),
                            StrUtil.blankToDefault(decision.getReason(), "准入拒绝"), "admission"));
            return store.insertAudit(audit);
        } catch (RuntimeException e) {
            log.warn("拒绝候选审计写入失败（不影响主任务）: {}", e.getMessage());
            return null;
        }
    }

    private WriteResult applySemantic(MemoryCandidate candidate) {
        var ownerKey = resolveOwnerKey(candidate);
        if (StrUtil.isBlank(candidate.getMemoryKey()) || StrUtil.isBlank(ownerKey)) {
            return policy("语义候选缺少 memoryKey 或 ownerKey");
        }
        var current = store.findActiveSemantic(
                new MemoryKey(candidate.getScope(), ownerKey, candidate.getMemoryKey()));
        if (current.isPresent()) {
            var resolution = SemanticConflictResolver.resolve(current.get(), candidate);
            if (!resolution.candidateWins()) {
                var audit = AuditEntries.fromCandidate(candidate, AuditAction.REJECT,
                        AuditChange.reject(current.get().getId(), current.get().getValue(),
                                candidate.getValue(), resolution.reason(), "conflict"));
                var auditId = store.insertAudit(audit);
                return WriteResult.builder()
                        .outcome(WriteOutcome.REJECTED_CONFLICT)
                        .memoryId(current.get().getId())
                        .version(current.get().getVersion())
                        .auditId(auditId)
                        .reason(resolution.reason())
                        .build();
            }
            var record = toSemanticRecord(candidate, current.get());
            var embedding = embed(record.getValue());
            var audit = AuditEntries.fromCandidate(candidate, AuditAction.UPDATE,
                    AuditChange.update(record.getId(), current.get().getValue(), record.getValue(),
                            "冲突裁决：新值胜出（" + resolution.reason() + "）", "system"));
            var updated = store.updateRecordWithAudit(record, embedding, audit);
            return updated ? updated(record, audit) : failed("更新未生效");
        }
        var record = toSemanticRecord(candidate, null);
        var embedding = embed(record.getValue());
        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT,
                AuditChange.insert(record.getValue(), "准入通过", "system"));
        var inserted = store.insertRecordWithAudit(record, embedding, audit);
        return inserted(inserted, audit);
    }

    private WriteResult applyEpisodic(MemoryCandidate candidate) {
        if (StrUtil.isBlank(candidate.getOriginTaskId())) {
            return policy("情景候选缺少 originTaskId");
        }
        var existing = store.findEpisodicByTaskId(candidate.getOriginTaskId());
        if (existing.isPresent()) {
            return WriteResult.builder()
                    .outcome(WriteOutcome.DUPLICATE)
                    .memoryId(existing.get().getId())
                    .version(existing.get().getVersion())
                    .reason("同一任务已存在情景记忆")
                    .build();
        }
        var record = toEpisodicRecord(candidate);
        var embedding = embed(record.getSummary());
        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT,
                AuditChange.insert(record.getSummary(), "准入通过", "system"));
        var inserted = store.insertRecordWithAudit(record, embedding, audit);
        return inserted(inserted, audit);
    }

    private MemoryRecord toSemanticRecord(MemoryCandidate candidate, MemoryRecord current) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return MemoryRecord.builder()
                .id(current == null ? null : current.getId())
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(candidate.getScope())
                .ownerKey(resolveOwnerKey(candidate))
                .memoryKey(candidate.getMemoryKey())
                .taskId(candidate.getOriginTaskId())
                .conversationId(candidate.getOriginConversationId())
                .goal(current == null ? null : current.getGoal())
                .value(StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()))
                .summary(truncate(candidate.getSummary(), props.getMaxSummaryChars()))
                .confidence(candidate.getConfidence())
                .source(candidate.getSource())
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .artifactRefs(current == null ? new ArrayList<>() : current.getArtifactRefs())
                .version(current == null ? 1 : current.getVersion() + 1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .expiresAt(current == null ? null : current.getExpiresAt())
                .build();
    }

    private MemoryRecord toEpisodicRecord(MemoryCandidate candidate) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return MemoryRecord.builder()
                .recordType(MemoryRecordType.EPISODIC)
                .scope(candidate.getScope())
                .ownerKey(resolveOwnerKey(candidate))
                .taskId(candidate.getOriginTaskId())
                .conversationId(candidate.getOriginConversationId())
                .goal(candidate.getMemoryKey())
                .value(candidate.getValue())
                .summary(truncate(StrUtil.blankToDefault(candidate.getSummary(), candidate.getValue()),
                        props.getMaxSummaryChars()))
                .outcome(TaskStatus.SUCCEEDED)
                .confidence(candidate.getConfidence())
                .source(candidate.getSource())
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .artifactRefs(artifactRefs(candidate.getEvidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .build();
    }

    private String resolveOwnerKey(MemoryCandidate candidate) {
        return switch (candidate.getScope()) {
            case GLOBAL -> "global";
            case CONVERSATION -> StrUtil.blankToDefault(
                    candidate.getOriginConversationId(), candidate.getOwnerKey());
            case PROJECT -> candidate.getOwnerKey();
        };
    }

    private float[] embed(String text) {
        var vector = embeddingPort.embed(StrUtil.nullToEmpty(text));
        if (vector == null || vector.length == 0) {
            throw new IllegalStateException("embedding empty");
        }
        return vector;
    }

    private static List<String> artifactRefs(List<EvidenceRef> evidence) {
        if (evidence == null) {
            return new ArrayList<>();
        }
        return evidence.stream()
                .filter(ref -> ref != null
                        && (ref.getKind() == EvidenceKind.ARTIFACT || ref.getKind() == EvidenceKind.REPORT)
                        && StrUtil.isNotBlank(ref.getRef()))
                .map(EvidenceRef::getRef)
                .distinct()
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    private static WriteResult inserted(MemoryRecord record, AuditEntry audit) {
        return WriteResult.builder()
                .outcome(WriteOutcome.INSERTED)
                .memoryId(record.getId())
                .version(record.getVersion())
                .auditId(audit.getAuditId())
                .reason("写入成功")
                .build();
    }

    private static WriteResult updated(MemoryRecord record, AuditEntry audit) {
        return WriteResult.builder()
                .outcome(WriteOutcome.UPDATED)
                .memoryId(record.getId())
                .version(record.getVersion())
                .auditId(audit.getAuditId())
                .reason("更新成功")
                .build();
    }

    private static WriteResult policy(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.REJECTED_POLICY).reason(reason).build();
    }

    private static WriteResult failed(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.FAILED).reason(reason).build();
    }

    private static AdmissionDecision rejected(String reason) {
        return AdmissionDecision.builder()
                .accepted(false).outcome(AdmissionOutcome.REJECT).reason(reason)
                .decidedAt(System.currentTimeMillis()).build();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        if (maxChars <= 1) {
            return text.substring(0, maxChars);
        }
        return text.substring(0, maxChars - 1) + "…";
    }

    @Override
    public RecallResult recall(RecallQuery query) {
        if (!props.isEnabled() || query == null || StrUtil.isBlank(query.getQuery())) {
            return RecallResult.builder().degraded(false).build();
        }
        var types = normalizeTypes(query.getTypes());
        if (types.isEmpty()) {
            return RecallResult.builder().degraded(false).build();
        }
        if (!store.isAvailable()) {
            return RecallResult.builder().degraded(true).build();
        }
        float[] vector;
        try {
            vector = embed(query.getQuery());
        } catch (RuntimeException e) {
            log.warn("长期记忆查询嵌入失败（降级为空）: {}", e.getMessage());
            return RecallResult.builder().degraded(true).build();
        }
        var effective = RecallQuery.builder()
                .query(query.getQuery())
                .conversationId(query.getConversationId())
                .types(types)
                .topK(query.getTopK() > 0 ? query.getTopK() : props.getRecallTopK())
                .minScore(query.getMinScore() > 0 ? query.getMinScore() : props.getMinScore())
                .maxChars(query.getMaxChars() > 0 ? query.getMaxChars() : DEFAULT_RECALL_MAX_CHARS)
                .build();
        try {
            var ranked = RecallRanker.rank(store.recall(vector, effective), effective.getTopK());
            var trimmed = RecallBudgetTrimmer.trim(ranked, effective.getMaxChars());
            return RecallResult.builder()
                    .hits(trimmed.hits())
                    .omitted(trimmed.omitted())
                    .degraded(false)
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆召回失败（降级为空）: {}", e.getMessage());
            return RecallResult.builder().degraded(true).build();
        }
    }

    private static List<MemoryType> normalizeTypes(List<MemoryType> types) {
        if (types == null || types.isEmpty()) {
            return List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        }
        return types.stream()
                .filter(type -> type == MemoryType.SEMANTIC || type == MemoryType.EPISODIC)
                .distinct()
                .toList();
    }

    @Override
    public Optional<MemoryRecord> get(MemoryRef ref) {
        if (ref == null || !ref.isValid() || ref.type() == MemoryType.PREFERENCE) {
            return Optional.empty();
        }
        return store.findById(ref);
    }

    @Override
    public List<MemoryRecord> query(MemoryQuery query) {
        if (query == null || query.getType() == MemoryType.PREFERENCE) {
            return List.of();
        }
        return store.query(query);
    }

    @Override
    public List<AuditEntry> audit(MemoryRef ref) {
        if (ref == null || !ref.isValid()) {
            return List.of();
        }
        return store.findAudit(ref);
    }

    @Override
    public DeleteResult delete(MemoryRef ref, DeleteRequest request) {
        if (ref == null || !ref.isValid() || ref.type() == MemoryType.PREFERENCE) {
            return notFound("仅支持语义/情景记忆");
        }
        var current = store.findById(ref);
        if (current.isEmpty() || current.get().getStatus() == MemoryStatus.DELETED) {
            return notFound("记录不存在或已删除");
        }
        var delete = request == null ? new DeleteRequest(null, null, false) : request;
        var audit = AuditEntries.fromRecord(current.get(),
                delete.purge() ? AuditAction.PURGE : AuditAction.DELETE,
                AuditChange.forRecord(current.get(), delete.resolvedReason(), delete.resolvedActor()));
        try {
            var ok = delete.purge()
                    ? store.purgeRecordWithAudit(ref.id(), audit)
                    : store.softDeleteRecordWithAudit(ref.id(), System.currentTimeMillis(), audit);
            if (!ok) {
                return notFound("记录不存在或已删除");
            }
            return DeleteResult.builder()
                    .outcome(delete.purge() ? DeleteOutcome.PURGED : DeleteOutcome.SOFT_DELETED)
                    .auditId(audit.getAuditId())
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆删除失败: {}", e.getMessage());
            return notFound("存储不可用，删除未生效");
        }
    }

    private static DeleteResult notFound(String reason) {
        return DeleteResult.builder().outcome(DeleteOutcome.NOT_FOUND).reason(reason).build();
    }
}
