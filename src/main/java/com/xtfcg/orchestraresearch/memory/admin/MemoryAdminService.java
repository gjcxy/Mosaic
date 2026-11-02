package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 记忆调试读取与删除：只读各层，删除委托服务层；不写业务数据、不调用 LLM。
 */
@Service
public class MemoryAdminService {

    private final SessionMemoryService sessionMemoryService;
    private final WorkingMemoryService workingMemoryService;
    private final WorkingMemoryMerger workingMemoryMerger;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;

    public MemoryAdminService(SessionMemoryService sessionMemoryService,
                              WorkingMemoryService workingMemoryService,
                              WorkingMemoryMerger workingMemoryMerger,
                              LongTermMemoryService longTermMemoryService,
                              PreferenceService preferenceService) {
        this.sessionMemoryService = sessionMemoryService;
        this.workingMemoryService = workingMemoryService;
        this.workingMemoryMerger = workingMemoryMerger;
        this.longTermMemoryService = longTermMemoryService;
        this.preferenceService = preferenceService;
    }

    public SessionState session(String conversationId) {
        return sessionMemoryService.load(conversationId);
    }

    public TaskDebugView task(String taskId) {
        var merged = workingMemoryMerger.merge(workingMemoryService.loadAll(taskId));
        return new TaskDebugView(merged.getState(),
                workingMemoryService.restore(taskId).orElse(null),
                merged.getOmittedPartitions(),
                merged.getMergedGroupIds());
    }

    public List<GroupPartition> partitions(String taskId) {
        return workingMemoryService.loadAll(taskId);
    }

    public List<MemoryRecord> queryLongTerm(MemoryQuery query) {
        return longTermMemoryService.query(query);
    }

    public List<AuditEntry> longTermAudit(MemoryType type, long id) {
        return longTermMemoryService.audit(type, id);
    }

    public DeleteResult deleteLongTerm(MemoryType type, long id, String actor, String reason, boolean purge) {
        return longTermMemoryService.delete(type, id, actor, reason, purge);
    }

    public List<UserPreference> queryPreferences(MemoryScope scope, String ownerKey) {
        return preferenceService.query(scope, ownerKey);
    }

    public DeleteResult deletePreference(long id, String actor, String reason, boolean purge) {
        return preferenceService.delete(id, actor, reason, purge);
    }

    public List<AuditEntry> preferenceAudit(long id) {
        return preferenceService.audit(id);
    }

    public record TaskDebugView(TaskState state,
                                ResumeView resumeView,
                                List<WorkingMemoryMergeResult.OmittedPartition> omittedPartitions,
                                List<String> mergedGroupIds) {
    }
}
