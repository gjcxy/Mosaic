package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.shared.CleanupReport;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.shortterm.TaskSummary;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 短期记忆编排：窗口淘汰、摘要合并、任务引用与清理；存储故障只降级。
 */
@Slf4j
@Service
public class DefaultSessionMemoryService implements SessionMemoryService {

    private final SessionStateStore store;
    private final SessionSummaryConsolidator consolidator;
    private final SessionMemoryProperties props;

    public DefaultSessionMemoryService(SessionStateStore store,
                                       SessionSummaryConsolidator consolidator,
                                       SessionMemoryProperties props) {
        this.store = store;
        this.consolidator = consolidator;
        this.props = props;
    }

    @Override
    public SessionState load(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return SessionState.builder().conversationId(conversationId).build();
        }
        return store.find(conversationId)
                .orElseGet(() -> SessionState.builder().conversationId(conversationId).build());
    }

    @Override
    public void addTurn(String conversationId, SessionState.RecentMessage... messages) {
        if (StrUtil.isBlank(conversationId) || messages == null || messages.length == 0) {
            return;
        }
        var state = load(conversationId);
        var window = SessionWindowReducer.reduce(new SessionWindowInput(
                state.getRecentMessages(), Arrays.asList(messages), props.getWindowSize()));
        var consolidated = consolidator.consolidate(new ConsolidationInput(
                state.getRollingSummary(), state.getOverflowMessages(), window.evictedMessages()));

        var now = System.currentTimeMillis();
        var updated = copyWithSession(state)
                .conversationId(conversationId)
                .recentMessages(window.recentMessages())
                .overflowMessages(consolidated.overflowMessages())
                .rollingSummary(consolidated.rollingSummary())
                .summaryUpdatedAt(consolidated.summaryChanged()
                        ? Long.valueOf(now) : state.getSummaryUpdatedAt())
                .updatedAt(now)
                .expiresAt(expiresAt(now))
                .build();
        store.save(updated);
    }

    @Override
    public SessionState mergeTaskOutcome(String conversationId, TaskSummary summary) {
        if (StrUtil.isBlank(conversationId)
                || summary == null || StrUtil.isBlank(summary.getTaskId())) {
            return load(conversationId);
        }
        var state = load(conversationId);
        var refs = new ArrayList<SessionState.TaskRef>();
        for (var ref : safe(state.getTaskRefs())) {
            if (ref != null && !summary.getTaskId().equals(ref.getTaskId())) {
                refs.add(ref);
            }
        }
        refs.add(SessionState.TaskRef.builder()
                .taskId(summary.getTaskId())
                .goal(summary.getGoal())
                .status(summary.getStatus())
                .summary(summary.getSummary())
                .artifactRefs(new ArrayList<>(safe(summary.getArtifactRefs())))
                .endedAt(summary.getEndedAt())
                .build());
        var maxRefs = Math.max(1, props.getMaxTaskRefs());
        if (refs.size() > maxRefs) {
            refs = new ArrayList<>(refs.subList(refs.size() - maxRefs, refs.size()));
        }

        var status = summary.getStatus() == null ? TaskStatus.RUNNING : summary.getStatus();
        var unfinished = switch (status) {
            case SUCCEEDED -> summary.getTaskId().equals(state.getUnfinishedTaskId())
                    ? null : state.getUnfinishedTaskId();
            case FAILED, CANCELLED -> summary.getTaskId();
            case RUNNING -> state.getUnfinishedTaskId();
        };

        var now = System.currentTimeMillis();
        var updated = copyWithSession(state)
                .conversationId(conversationId)
                .lastTaskId(summary.getTaskId())
                .unfinishedTaskId(unfinished)
                .taskRefs(refs)
                .updatedAt(now)
                .expiresAt(expiresAt(now))
                .build();
        store.save(updated);
        return updated;
    }

    @Override
    public void clear(String conversationId) {
        store.delete(conversationId);
    }

    @Override
    public CleanupReport cleanup() {
        return CleanupReport.builder()
                .removedSessions(store.cleanup())
                .build();
    }

    private long expiresAt(long now) {
        return now + Duration.ofHours(Math.max(1, props.getTtlHours())).toMillis();
    }

    private static SessionState.SessionStateBuilder copyWithSession(SessionState state) {
        return SessionState.builder()
                .schemaVersion(state.getSchemaVersion())
                .conversationId(state.getConversationId())
                .rollingSummary(state.getRollingSummary())
                .recentMessages(new ArrayList<>(safe(state.getRecentMessages())))
                .overflowMessages(new ArrayList<>(safe(state.getOverflowMessages())))
                .lastTaskId(state.getLastTaskId())
                .unfinishedTaskId(state.getUnfinishedTaskId())
                .taskRefs(new ArrayList<>(safe(state.getTaskRefs())))
                .activeConstraints(new ArrayList<>(safe(state.getActiveConstraints())))
                .summaryUpdatedAt(state.getSummaryUpdatedAt())
                .updatedAt(state.getUpdatedAt())
                .expiresAt(state.getExpiresAt());
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
