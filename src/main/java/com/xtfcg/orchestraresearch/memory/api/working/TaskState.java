package com.xtfcg.orchestraresearch.memory.api.working;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 工作记忆合并后的完整结构化任务状态。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskState {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private TaskIdentity identity;
    private String goal;
    @Builder.Default
    private List<Constraint> constraints = new ArrayList<>();
    @Builder.Default
    private List<PlanItem> plan = new ArrayList<>();
    @Builder.Default
    private List<ToolResultRef> toolResults = new ArrayList<>();
    @Builder.Default
    private List<Todo> todos = new ArrayList<>();
    @Builder.Default
    private List<Fact> facts = new ArrayList<>();
    @Builder.Default
    private List<Entity> entities = new ArrayList<>();
    @Builder.Default
    private List<String> openQuestions = new ArrayList<>();
    private String rollingSummary;
    private TaskStatus status;
    private int step;
    private long createdAt;
    private long updatedAt;

    /** 任务约束，带来源与证据。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Constraint {
        private String id;
        private String text;
        private MemorySource source;
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private boolean temporary;
        private long observedAt;
    }

    /** 工作计划项，含执行状态与产物引用。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlanItem {
        private String id;
        private String agent;
        private String description;
        private PlanItemStatus status;
        @Builder.Default
        private List<String> dependsOn = new ArrayList<>();
        private String resultRef;
        private int round;
        private int ordinal;
        private int maxStep;
        private String groupId;
    }

    /** 工具结果的摘要引用（不存完整输出）。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ToolResultRef {
        private String stepId;
        private String tool;
        private String status;
        private String summary;
        private String artifactRef;
        private long observedAt;
    }

    /** 任务待办项。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Todo {
        private String id;
        private String text;
        private TodoStatus status;
    }

    /** 带证据与置信度的事实。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Fact {
        private String key;
        private String text;
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private double confidence;
        private MemorySource source;
        private long observedAt;
    }

    /** 带证据与属性的实体追踪记录。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entity {
        private String key;
        private EntityType type;
        private String name;
        @Builder.Default
        private Map<String, String> attributes = new java.util.LinkedHashMap<>();
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private double confidence;
        private MemorySource source;
        private int firstSeenRound;
        private long updatedAt;
    }
}
