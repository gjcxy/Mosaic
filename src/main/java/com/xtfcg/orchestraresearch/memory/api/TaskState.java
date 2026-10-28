package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskState {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private Identity identity;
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

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Identity {
        private String conversationId;
        private String taskId;
    }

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
    }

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

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Todo {
        private String id;
        private String text;
        private TodoStatus status;
    }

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
        private int firstSeenRound;
        private long updatedAt;
    }
}
