package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.api.context.ContextAssembler;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.SessionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.shortterm.TaskSummary;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.GroupIdAllocator;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 任务记忆生命周期：begin → 分区写入 → merge → 成功晋升/取消收尾；所有故障只降级。
 */
@Slf4j
@Service
public class DefaultTaskMemoryCoordinator implements TaskMemoryCoordinator {

    private final WorkingMemoryService workingMemoryService;
    private final SessionMemoryService sessionMemoryService;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;
    private final PromotionService promotionService;
    private final ContextAssembler contextAssembler;
    private final LegacySessionMigrator legacySessionMigrator;
    private final LegacyCheckpointBridge legacyCheckpointBridge;

    public DefaultTaskMemoryCoordinator(WorkingMemoryService workingMemoryService,
                                        SessionMemoryService sessionMemoryService,
                                        LongTermMemoryService longTermMemoryService,
                                        PreferenceService preferenceService,
                                        PromotionService promotionService,
                                        ContextAssembler contextAssembler,
                                        LegacySessionMigrator legacySessionMigrator,
                                        LegacyCheckpointBridge legacyCheckpointBridge) {
        this.workingMemoryService = workingMemoryService;
        this.sessionMemoryService = sessionMemoryService;
        this.longTermMemoryService = longTermMemoryService;
        this.preferenceService = preferenceService;
        this.promotionService = promotionService;
        this.contextAssembler = contextAssembler;
        this.legacySessionMigrator = legacySessionMigrator;
        this.legacyCheckpointBridge = legacyCheckpointBridge;
    }

    @Override
    public MemorySession begin(SessionStartRequest request) {
        var conversationId = request.conversationId();
        var taskId = UUID.randomUUID().toString();
        var sessionState = loadSession(conversationId);
        var resumeView = restore(sessionState, conversationId);
        try {
            workingMemoryService.start(
                    TaskIdentity.builder().conversationId(conversationId).taskId(taskId).build(),
                    new PartitionStartRequest(GroupIdAllocator.ROOT, null, 0, 0, "planner",
                            request.userText()));
        } catch (RuntimeException e) {
            log.warn("工作记忆根分区创建失败（任务继续）: {}", e.getMessage());
        }
        return MemorySession.builder()
                .conversationId(conversationId)
                .taskId(taskId)
                .ownerKey(conversationId)
                .userId(request.userId())
                .userText(request.userText())
                .resumed(resumeView != null)
                .sessionState(sessionState)
                .resumeView(resumeView)
                .activePartitions(new ArrayList<>(List.of(GroupIdAllocator.ROOT)))
                .build();
    }

    @Override
    public ContextBundle assemble(MemorySession session, int tokenBudget) {
        if (session == null) {
            return ContextBundle.builder().build();
        }
        ensureStableCaches(session);
        try {
            return contextAssembler.assemble(ContextRequest.builder()
                    .conversationId(session.getConversationId())
                    .userId(session.getUserId())
                    .ownerKey(session.getOwnerKey())
                    .taskId(session.getTaskId())
                    .taskText(session.getUserText())
                    .tokenBudget(tokenBudget)
                    .includeLongTerm(true)
                    .sessionState(session.getSessionState())
                    .resumeView(session.getResumeView())
                    .preferenceCache(session.getPreferenceCache())
                    .semanticRecallCache(session.getSemanticRecallCache())
                    .episodicRecallCache(session.getEpisodicRecallCache())
                    .build());
        } catch (RuntimeException e) {
            log.warn("上下文装配失败（本次无记忆区）: {}", e.getMessage());
            return ContextBundle.builder().build();
        }
    }

    @Override
    public GroupPartition onStepStarted(MemorySession session, PartitionStartRequest request) {
        if (session == null || request == null || StrUtil.isBlank(request.groupId())) {
            return null;
        }
        try {
            var partition = workingMemoryService.start(
                    TaskIdentity.builder()
                            .conversationId(session.getConversationId())
                            .taskId(session.getTaskId()).build(),
                    request);
            addPartition(session, request.groupId());
            return partition;
        } catch (RuntimeException e) {
            log.warn("工作记忆分区创建失败（任务继续）: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void onStepCompleted(MemorySession session, PartitionWrite write) {
        if (session == null || write == null) {
            return;
        }
        try {
            workingMemoryService.append(write);
            addPartition(session, write.getGroupId());
        } catch (RuntimeException e) {
            log.warn("工作记忆分区写入失败（任务继续）: {}", e.getMessage());
        }
    }

    @Override
    public TaskState merge(MemorySession session) {
        if (session == null || StrUtil.isBlank(session.getTaskId())) {
            return TaskState.builder().status(TaskStatus.RUNNING).build();
        }
        try {
            return workingMemoryService.merge(session.getTaskId());
        } catch (RuntimeException e) {
            log.warn("工作记忆合并失败（降级为空状态）: {}", e.getMessage());
            return TaskState.builder().status(TaskStatus.RUNNING).build();
        }
    }

    @Override
    public void onTaskFinished(MemorySession session, TaskOutcome outcome) {
        if (session == null || session.isFinished()) {
            return;
        }
        synchronized (session) {
            if (session.isFinished()) {
                return;
            }
            session.setFinished(true);
            var safeOutcome = outcome == null
                    ? TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build() : outcome;
            var status = safeOutcome.getStatus() == null ? TaskStatus.SUCCEEDED : safeOutcome.getStatus();
            var finalResult = StrUtil.nullToEmpty(safeOutcome.getFinalResult());
            var merged = merge(session);
            finishWorking(session, status, safeOutcome);
            saveShortTermTurn(session, safeOutcome, finalResult, status);
            if (status == TaskStatus.SUCCEEDED) {
                promote(session, safeOutcome, merged);
            }
        }
    }

    @Override
    public void onTaskCancelled(MemorySession session, String reason) {
        if (session == null || session.isFinished()) {
            return;
        }
        synchronized (session) {
            if (session.isFinished()) {
                return;
            }
            session.setFinished(true);
            finishWorking(session, TaskStatus.CANCELLED,
                    TaskOutcome.builder().status(TaskStatus.CANCELLED).finalResult("").build());
            try {
                sessionMemoryService.mergeTaskOutcome(session.getConversationId(), TaskSummary.builder()
                        .taskId(session.getTaskId())
                        .goal(session.getUserText())
                        .status(TaskStatus.CANCELLED)
                        .summary(StrUtil.maxLength(StrUtil.nullToEmpty(reason), 500))
                        .endedAt(System.currentTimeMillis())
                        .build());
            } catch (RuntimeException e) {
                log.warn("取消会话状态写入失败（任务继续）: {}", e.getMessage());
            }
        }
    }

    private void finishWorking(MemorySession session, TaskStatus status, TaskOutcome outcome) {
        try {
            workingMemoryService.finish(
                    TaskIdentity.builder()
                            .conversationId(session.getConversationId())
                            .taskId(session.getTaskId()).build(),
                    status, outcome);
        } catch (RuntimeException e) {
            log.warn("工作记忆终态写入失败（任务继续）: {}", e.getMessage());
        }
    }

    private void saveShortTermTurn(MemorySession session, TaskOutcome outcome,
                                   String finalResult, TaskStatus status) {
        var now = System.currentTimeMillis();
        try {
            var messages = new ArrayList<SessionState.RecentMessage>();
            messages.add(SessionState.RecentMessage.builder()
                    .role(MessageRole.USER).text(session.getUserText())
                    .taskId(session.getTaskId()).at(now).build());
            if (StrUtil.isNotBlank(finalResult)) {
                messages.add(SessionState.RecentMessage.builder()
                        .role(MessageRole.ASSISTANT).text(finalResult)
                        .taskId(session.getTaskId()).at(now).build());
            }
            sessionMemoryService.addTurn(session.getConversationId(),
                    messages.toArray(new SessionState.RecentMessage[0]));
        } catch (RuntimeException e) {
            log.warn("短期记忆写入失败（任务继续）: {}", e.getMessage());
        }
        try {
            sessionMemoryService.mergeTaskOutcome(session.getConversationId(), TaskSummary.builder()
                    .taskId(session.getTaskId())
                    .goal(session.getUserText())
                    .status(status)
                    .summary(StrUtil.maxLength(finalResult, 500))
                    .artifactRefs(outcome.getArtifactRefs() == null ? List.of()
                            : outcome.getArtifactRefs().stream()
                            .map(EvidenceRef::getRef).toList())
                    .endedAt(now)
                    .build());
        } catch (RuntimeException e) {
            log.warn("会话任务引用写入失败（任务继续）: {}", e.getMessage());
        }
    }

    private void promote(MemorySession session, TaskOutcome outcome, TaskState merged) {
        try {
            var sessionState = session.getSessionState() == null
                    ? SessionState.builder().conversationId(session.getConversationId()).build()
                    : session.getSessionState();
            var result = promotionService.promote(outcome, merged, sessionState);
            for (var item : result.getItems()) {
                var candidate = item.getCandidate();
                var decision = item.getDecision();
                if (candidate == null || decision == null) {
                    continue;
                }
                try {
                    if (decision.isAccepted()) {
                        if (candidate.getType() == MemoryType.PREFERENCE) {
                            candidate.setUserId(session.getUserId());
                            preferenceService.apply(candidate, decision);
                        } else {
                            longTermMemoryService.apply(candidate, decision);
                        }
                    } else {
                        longTermMemoryService.auditRejection(candidate, decision);
                    }
                } catch (RuntimeException e) {
                    log.warn("记忆晋升落库失败（不影响主任务）: {}", e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("记忆晋升失败（不影响主任务）: {}", e.getMessage());
        }
    }

    private void ensureStableCaches(MemorySession session) {
        if (session.getPreferenceCache() == null) {
            session.setPreferenceCache(safePreferences(session));
        }
        if (session.getSemanticRecallCache() == null) {
            session.setSemanticRecallCache(safeRecall(session, MemoryType.SEMANTIC));
        }
        if (session.getEpisodicRecallCache() == null) {
            session.setEpisodicRecallCache(safeRecall(session, MemoryType.EPISODIC));
        }
    }

    private List<UserPreference> safePreferences(MemorySession session) {
        try {
            return preferenceService.load(
                    new PreferenceLoadRequest(session.getConversationId(), session.getUserId()));
        } catch (RuntimeException e) {
            log.warn("用户偏好读取失败（本次为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private List<RecallHit> safeRecall(MemorySession session, MemoryType type) {
        try {
            var result = longTermMemoryService.recall(RecallQuery.builder()
                    .query(session.getUserText())
                    .conversationId(session.getConversationId())
                    .types(List.of(type))
                    .build());
            return result == null ? List.of() : result.getHits();
        } catch (RuntimeException e) {
            log.warn("长期记忆召回失败（本次为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private SessionState loadSession(String conversationId) {
        try {
            legacySessionMigrator.migrate(conversationId);
        } catch (RuntimeException e) {
            log.warn("旧会话迁移失败（继续）: {}", e.getMessage());
        }
        try {
            var state = sessionMemoryService.load(conversationId);
            return state == null ? SessionState.builder().conversationId(conversationId).build() : state;
        } catch (RuntimeException e) {
            log.warn("会话状态读取失败（本次为空）: {}", e.getMessage());
            return SessionState.builder().conversationId(conversationId).build();
        }
    }

    private ResumeView restore(SessionState sessionState, String conversationId) {
        if (sessionState != null && StrUtil.isNotBlank(sessionState.getUnfinishedTaskId())) {
            try {
                var view = workingMemoryService.restore(sessionState.getUnfinishedTaskId());
                if (view.isPresent()) {
                    return view.get();
                }
            } catch (RuntimeException e) {
                log.warn("工作记忆恢复视图读取失败（尝试旧断点）: {}", e.getMessage());
            }
        }
        try {
            return legacyCheckpointBridge.load(conversationId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("旧断点读取失败（本次无恢复视图）: {}", e.getMessage());
            return null;
        }
    }

    private static void addPartition(MemorySession session, String groupId) {
        if (StrUtil.isBlank(groupId) || session.getActivePartitions() == null) {
            return;
        }
        if (!session.getActivePartitions().contains(groupId)) {
            session.getActivePartitions().add(groupId);
        }
    }
}
