package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditChange;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteResult;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceKey;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceOwners;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 默认偏好服务：CONVERSATION > GLOBAL；只写 USER_EXPLICIT；变更/删除审计写 memory_record。
 */
@Slf4j
@Service
public class DefaultPreferenceService implements PreferenceService {

    private final PreferenceStore store;
    private final PreferenceProperties props;

    public DefaultPreferenceService(PreferenceStore store, PreferenceProperties props) {
        this.store = store;
        this.props = props;
    }

    @Override
    public List<UserPreference> load(PreferenceLoadRequest request) {
        if (!props.isEnabled() || request == null || StrUtil.isBlank(request.conversationId())) {
            return List.of();
        }
        var conversationId = request.conversationId();
        var userId = request.userId();
        var globalOwner = StrUtil.isNotBlank(userId)
                ? userId
                : StrUtil.blankToDefault(props.getDefaultOwner(), conversationId);
        var byKey = new LinkedHashMap<String, UserPreference>();
        for (var preference : store.loadActive(new PreferenceOwners(conversationId, globalOwner))) {
            if (preference == null || StrUtil.isBlank(preference.getPrefKey())) {
                continue;
            }
            var existing = byKey.get(preference.getPrefKey());
            if (existing == null || priority(preference.getScope()) > priority(existing.getScope())) {
                byKey.put(preference.getPrefKey(), preference);
            }
        }
        return byKey.values().stream()
                .sorted(Comparator.comparing(UserPreference::getPrefKey))
                .toList();
    }

    @Override
    public List<UserPreference> query(PreferenceQuery query) {
        if (!props.isEnabled() || query == null || !query.isValid()) {
            return List.of();
        }
        return store.queryActive(query);
    }

    @Override
    public WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision) {
        if (!props.isEnabled()) {
            return policy("用户偏好未启用");
        }
        if (candidate == null || decision == null || !decision.isAccepted()) {
            return policy("未准入候选不得写入");
        }
        if (candidate.getType() != MemoryType.PREFERENCE) {
            return policy("仅接受偏好候选");
        }
        if (candidate.getSource() != MemorySource.USER_EXPLICIT) {
            return policy("偏好只接受 USER_EXPLICIT");
        }
        if (candidate.isTemporary()) {
            return policy("临时偏好不写入偏好表");
        }
        if (candidate.getScope() != MemoryScope.CONVERSATION
                && candidate.getScope() != MemoryScope.GLOBAL) {
            return policy("偏好作用域仅支持 CONVERSATION/GLOBAL");
        }
        if (StrUtil.isBlank(candidate.getMemoryKey())) {
            return policy("偏好缺少 prefKey");
        }
        var ownerKey = resolveOwnerKey(candidate);
        if (StrUtil.isBlank(ownerKey)) {
            return policy("偏好缺少 ownerKey");
        }
        try {
            var current = store.findActive(new PreferenceKey(
                    candidate.getScope(), ownerKey, candidate.getMemoryKey()));
            if (current.isEmpty()) {
                var preference = toPreference(candidate, ownerKey, null);
                var audit = AuditEntries.fromPreference(candidate, AuditAction.INSERT,
                        AuditChange.insert(preference.getPrefValue(), "偏好准入通过", "system"));
                var inserted = store.insertWithAudit(preference, audit);
                return WriteResult.builder()
                        .outcome(WriteOutcome.INSERTED)
                        .memoryId(inserted.getId())
                        .version(inserted.getVersion())
                        .auditId(audit.getAuditId())
                        .reason("写入成功")
                        .build();
            }
            var preference = toPreference(candidate, ownerKey, current.get());
            var audit = AuditEntries.fromPreference(candidate, AuditAction.UPDATE,
                    AuditChange.update(preference.getId(), current.get().getPrefValue(),
                            preference.getPrefValue(), "偏好更新", "system"));
            var updated = store.updateWithAudit(preference, audit);
            return updated
                    ? WriteResult.builder()
                    .outcome(WriteOutcome.UPDATED)
                    .memoryId(preference.getId())
                    .version(preference.getVersion())
                    .auditId(audit.getAuditId())
                    .reason("更新成功")
                    .build()
                    : failed("更新未生效");
        } catch (RuntimeException e) {
            log.warn("用户偏好写入失败（不影响主任务）: {}", e.getMessage());
            return failed("写入失败: " + e.getMessage());
        }
    }

    @Override
    public DeleteResult delete(long id, DeleteRequest request) {
        if (id <= 0) {
            return notFound("偏好不存在");
        }
        var current = store.findById(id);
        if (current.isEmpty() || current.get().getStatus() == MemoryStatus.DELETED) {
            return notFound("偏好不存在或已删除");
        }
        var delete = request == null ? new DeleteRequest(null, null, false) : request;
        var audit = AuditEntries.fromPreferenceRecord(current.get(),
                delete.purge() ? AuditAction.PURGE : AuditAction.DELETE,
                AuditChange.forPreference(current.get(), delete.resolvedReason(), delete.resolvedActor()));
        try {
            var ok = delete.purge()
                    ? store.purgeWithAudit(id, audit)
                    : store.softDeleteWithAudit(id, System.currentTimeMillis(), audit);
            if (!ok) {
                return notFound("偏好不存在或已删除");
            }
            return DeleteResult.builder()
                    .outcome(delete.purge() ? DeleteOutcome.PURGED : DeleteOutcome.SOFT_DELETED)
                    .auditId(audit.getAuditId())
                    .build();
        } catch (RuntimeException e) {
            log.warn("用户偏好删除失败: {}", e.getMessage());
            return notFound("存储不可用，删除未生效");
        }
    }

    @Override
    public List<AuditEntry> audit(long id) {
        return id <= 0 ? List.of() : store.findAudit(id);
    }

    private UserPreference toPreference(MemoryCandidate candidate, String ownerKey,
                                        UserPreference current) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return UserPreference.builder()
                .id(current == null ? null : current.getId())
                .scope(candidate.getScope())
                .ownerKey(ownerKey)
                .prefKey(candidate.getMemoryKey())
                .prefValue(StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()))
                .confidence(candidate.getConfidence())
                .source(MemorySource.USER_EXPLICIT)
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .version(current == null ? 1 : current.getVersion() + 1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .build();
    }

    private String resolveOwnerKey(MemoryCandidate candidate) {
        if (candidate.getScope() == MemoryScope.CONVERSATION) {
            return StrUtil.blankToDefault(candidate.getOriginConversationId(), candidate.getOwnerKey());
        }
        if (StrUtil.isNotBlank(candidate.getUserId())) {
            return candidate.getUserId();
        }
        var fallback = StrUtil.isNotBlank(props.getDefaultOwner())
                ? props.getDefaultOwner() : candidate.getOriginConversationId();
        return StrUtil.blankToDefault(fallback, "default-owner");
    }

    private static int priority(MemoryScope scope) {
        return scope == MemoryScope.CONVERSATION ? 2 : scope == MemoryScope.GLOBAL ? 1 : 0;
    }

    private static WriteResult policy(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.REJECTED_POLICY).reason(reason).build();
    }

    private static WriteResult failed(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.FAILED).reason(reason).build();
    }

    private static DeleteResult notFound(String reason) {
        return DeleteResult.builder().outcome(DeleteOutcome.NOT_FOUND).reason(reason).build();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
