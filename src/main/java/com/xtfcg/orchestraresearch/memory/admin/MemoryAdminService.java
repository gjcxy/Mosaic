package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 记忆调试读取与删除：只读各层，删除委托服务层；不写业务数据、不调用 LLM。
 */
@Service
@RequiredArgsConstructor
public class MemoryAdminService {

    private final SessionMemoryService sessionMemoryService;
    private final WorkingMemoryService workingMemoryService;
    private final WorkingMemoryMerger workingMemoryMerger;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;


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

    public List<AuditEntry> longTermAudit(MemoryRef ref) {
        return longTermMemoryService.audit(ref);
    }

    public DeleteResult deleteLongTerm(MemoryRef ref, DeleteRequest request) {
        return longTermMemoryService.delete(ref, request);
    }

    public List<UserPreference> queryPreferences(PreferenceQuery query) {
        return preferenceService.query(query);
    }

    public DeleteResult deletePreference(long id, DeleteRequest request) {
        return preferenceService.delete(id, request);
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
