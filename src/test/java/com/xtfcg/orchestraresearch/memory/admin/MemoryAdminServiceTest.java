package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MemoryAdminServiceTest {

    private SessionMemoryService sessionMemoryService;
    private WorkingMemoryService workingMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private MemoryAdminService service;

    @BeforeEach
    void setUp() {
        sessionMemoryService = mock(SessionMemoryService.class);
        workingMemoryService = mock(WorkingMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        service = new MemoryAdminService(sessionMemoryService, workingMemoryService,
                new WorkingMemoryMerger(new WorkingMemoryProperties()),
                longTermMemoryService, preferenceService);
    }

    @Test
    void sessionAndPartitionsDelegate() {
        var state = SessionState.builder().conversationId("conv-1").build();
        var partitions = List.of(GroupPartition.builder().build());
        when(sessionMemoryService.load("conv-1")).thenReturn(state);
        when(workingMemoryService.loadAll("task-1")).thenReturn(partitions);

        assertThat(service.session("conv-1")).isSameAs(state);
        assertThat(service.partitions("task-1")).isSameAs(partitions);
    }

    @Test
    void taskReturnsMergedStateResumeViewAndOmittedPartitions() {
        var root = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("root").build())
                .round(0).ordinal(0).seq(1).status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("目标").build())
                .updatedAt(1L).build();
        var incompatible = GroupPartition.builder()
                .schemaVersion("0")
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("solo#1").build())
                .build();
        var view = ResumeView.builder().targetTask("目标").build();
        when(workingMemoryService.loadAll("task-1")).thenReturn(List.of(root, incompatible));
        when(workingMemoryService.restore("task-1")).thenReturn(Optional.of(view));

        var result = service.task("task-1");

        assertThat(result.state().getGoal()).isEqualTo("目标");
        assertThat(result.resumeView()).isSameAs(view);
        assertThat(result.omittedPartitions())
                .extracting(WorkingMemoryMergeResult.OmittedPartition::getGroupId)
                .containsExactly("solo#1");
        assertThat(result.mergedGroupIds()).containsExactly("root");
    }

    @Test
    void longTermOperationsDelegate() {
        var query = MemoryQuery.builder().build();
        var record = MemoryRecord.builder().id(1L).build();
        var audit = AuditEntry.builder().auditId(2L).build();
        var deleted = DeleteResult.builder().outcome(DeleteOutcome.SOFT_DELETED).build();
        when(longTermMemoryService.query(query)).thenReturn(List.of(record));
        when(longTermMemoryService.audit(new MemoryRef(MemoryType.SEMANTIC, 1L)))
                .thenReturn(List.of(audit));
        when(longTermMemoryService.delete(new MemoryRef(MemoryType.SEMANTIC, 1L),
                new DeleteRequest("admin", "清理", false))).thenReturn(deleted);

        assertThat(service.queryLongTerm(query)).containsExactly(record);
        assertThat(service.longTermAudit(new MemoryRef(MemoryType.SEMANTIC, 1L)))
                .containsExactly(audit);
        assertThat(service.deleteLongTerm(new MemoryRef(MemoryType.SEMANTIC, 1L),
                new DeleteRequest("admin", "清理", false))).isSameAs(deleted);
    }

    @Test
    void preferenceOperationsDelegate() {
        var preference = UserPreference.builder().id(3L).build();
        var audit = AuditEntry.builder().auditId(4L).build();
        var deleted = DeleteResult.builder().outcome(DeleteOutcome.PURGED).build();
        when(preferenceService.query(new PreferenceQuery(MemoryScope.GLOBAL, "user-1")))
                .thenReturn(List.of(preference));
        when(preferenceService.audit(3L)).thenReturn(List.of(audit));
        when(preferenceService.delete(3L, new DeleteRequest("admin", "清理", true)))
                .thenReturn(deleted);

        assertThat(service.queryPreferences(new PreferenceQuery(MemoryScope.GLOBAL, "user-1")))
                .containsExactly(preference);
        assertThat(service.preferenceAudit(3L)).containsExactly(audit);
        assertThat(service.deletePreference(3L, new DeleteRequest("admin", "清理", true)))
                .isSameAs(deleted);
    }
}
