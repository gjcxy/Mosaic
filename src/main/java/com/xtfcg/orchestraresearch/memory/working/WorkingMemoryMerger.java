package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.api.working.TodoStatus;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 分区集合 → TaskState 的确定性合并：只读、不调用 LLM、不依赖到达顺序。
 */
@Component
public class WorkingMemoryMerger {

    private final WorkingMemoryProperties props;

    public WorkingMemoryMerger(WorkingMemoryProperties props) {
        this.props = props;
    }

    public WorkingMemoryMergeResult merge(List<GroupPartition> partitions) {
        var omitted = new ArrayList<WorkingMemoryMergeResult.OmittedPartition>();
        var compatible = new ArrayList<GroupPartition>();
        if (partitions != null) {
            for (var partition : partitions) {
                if (partition == null) {
                    continue;
                }
                if (!MemorySchemaVersion.CURRENT.equals(partition.getSchemaVersion())) {
                    omitted.add(omitted(partition, "incompatible schemaVersion"));
                    continue;
                }
                if (partition.getIdentity() == null
                        || StrUtil.isBlank(partition.getIdentity().getTaskId())
                        || StrUtil.isBlank(partition.getIdentity().getGroupId())) {
                    omitted.add(omitted(partition, "missing identity"));
                    continue;
                }
                compatible.add(partition);
            }
        }
        compatible.sort(partitionComparator());
        if (compatible.isEmpty()) {
            return WorkingMemoryMergeResult.builder()
                    .state(TaskState.builder().goal("").status(TaskStatus.RUNNING).build())
                    .omittedPartitions(omitted)
                    .build();
        }

        var root = compatible.get(0);
        var identity = TaskIdentity.builder()
                .conversationId(root.getIdentity().getConversationId())
                .taskId(root.getIdentity().getTaskId())
                .build();
        var constraints = new LinkedHashMap<String, TaskState.Constraint>();
        var constraintsRemove = new LinkedHashSet<String>();
        var plan = new LinkedHashMap<String, TaskState.PlanItem>();
        var toolResults = new LinkedHashMap<String, TaskState.ToolResultRef>();
        var todos = new LinkedHashMap<String, TaskState.Todo>();
        var todosRemove = new LinkedHashSet<String>();
        var facts = new LinkedHashMap<String, TaskState.Fact>();
        var entities = new LinkedHashMap<String, TaskState.Entity>();
        var openQuestions = new LinkedHashSet<String>();
        var resolveQuestions = new LinkedHashSet<String>();
        var summaries = new ArrayList<String>();
        var status = TaskStatus.RUNNING;
        var maxRound = 0;
        var createdAt = Long.MAX_VALUE;
        var updatedAt = Long.MIN_VALUE;
        var droppedToolResults = 0;
        var droppedFacts = 0;
        var droppedEntities = 0;

        for (var partition : compatible) {
            if (!GroupIdAllocator.TERMINAL.equals(partition.getIdentity().getGroupId())) {
                maxRound = Math.max(maxRound, partition.getRound());
            }
            createdAt = Math.min(createdAt, partition.getUpdatedAt());
            updatedAt = Math.max(updatedAt, partition.getUpdatedAt());
            var delta = partition.getState();
            if (delta == null) {
                continue;
            }
            for (var constraint : safe(delta.getConstraintsAdd())) {
                mergeConstraint(constraints, constraint);
            }
            constraintsRemove.addAll(safe(delta.getConstraintsRemove()));
            for (var item : safe(delta.getPlanUpsert())) {
                mergePlan(plan, item);
            }
            for (var result : safe(delta.getToolResultsAdd())) {
                putToolResult(toolResults, result);
            }
            for (var todo : safe(delta.getTodosUpsert())) {
                mergeTodo(todos, todo);
            }
            todosRemove.addAll(safe(delta.getTodosRemove()));
            for (var fact : safe(delta.getFactsAdd())) {
                mergeFact(facts, fact);
            }
            for (var entity : safe(delta.getEntitiesUpsert())) {
                mergeEntity(entities, entity);
            }
            openQuestions.addAll(safe(delta.getOpenQuestionsAdd()));
            resolveQuestions.addAll(safe(delta.getResolveQuestions()));
            if (StrUtil.isNotBlank(delta.getRollingSummary())) {
                summaries.add(delta.getRollingSummary());
            }
            if (GroupIdAllocator.TERMINAL.equals(partition.getIdentity().getGroupId())) {
                status = toTaskStatus(partition.getStatus());
            }
        }

        constraintsRemove.forEach(constraints::remove);
        todosRemove.forEach(todos::remove);
        openQuestions.removeAll(resolveQuestions);

        var toolList = capToolResults(toolResults.values());
        var factList = capFacts(facts.values());
        var entityList = capEntities(entities.values());
        droppedToolResults = toolList.dropped();
        droppedFacts = factList.dropped();
        droppedEntities = entityList.dropped();

        var state = TaskState.builder()
                .identity(identity)
                .goal(goal(compatible))
                .constraints(new ArrayList<>(constraints.values()))
                .plan(new ArrayList<>(plan.values()))
                .toolResults(toolList.items())
                .todos(new ArrayList<>(todos.values()))
                .facts(factList.items())
                .entities(entityList.items())
                .openQuestions(new ArrayList<>(openQuestions))
                .rollingSummary(buildSummary(summaries, droppedToolResults, droppedFacts,
                        droppedEntities, props.getSummaryMaxChars()))
                .status(status)
                .step(maxRound)
                .createdAt(createdAt == Long.MAX_VALUE ? 0 : createdAt)
                .updatedAt(updatedAt == Long.MIN_VALUE ? 0 : updatedAt)
                .build();

        return WorkingMemoryMergeResult.builder()
                .state(state)
                .omittedPartitions(omitted)
                .mergedGroupIds(compatible.stream()
                        .map(p -> p.getIdentity().getGroupId()).toList())
                .build();
    }

    private static WorkingMemoryMergeResult.OmittedPartition omitted(GroupPartition partition,
                                                                     String reason) {
        var groupId = partition.getIdentity() == null ? "" : partition.getIdentity().getGroupId();
        return WorkingMemoryMergeResult.OmittedPartition.builder()
                .groupId(groupId).reason(reason).build();
    }

    private static Comparator<GroupPartition> partitionComparator() {
        return Comparator
                .comparingInt(GroupPartition::getRound)
                .thenComparingInt(GroupPartition::getOrdinal)
                .thenComparingInt(p -> GroupIdAllocator.ROOT.equals(p.getIdentity().getGroupId()) ? 0 : 1)
                .thenComparing(p -> StrUtil.nullToEmpty(p.getIdentity().getGroupId()));
    }

    private static String goal(List<GroupPartition> partitions) {
        for (var partition : partitions) {
            if (partition.getState() != null && StrUtil.isNotBlank(partition.getState().getGoal())) {
                return partition.getState().getGoal();
            }
        }
        return "";
    }

    private static void mergeConstraint(Map<String, TaskState.Constraint> map,
                                        TaskState.Constraint candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null || compareConstraint(candidate, current) > 0) {
            map.put(candidate.getId(), candidate);
        }
    }

    private static int compareConstraint(TaskState.Constraint left, TaskState.Constraint right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byEvidence = Integer.compare(size(left.getEvidenceRefs()), size(right.getEvidenceRefs()));
        if (byEvidence != 0) {
            return byEvidence;
        }
        var byTime = Long.compare(left.getObservedAt(), right.getObservedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getText()).compareTo(StrUtil.nullToEmpty(right.getText()));
    }

    private static void mergePlan(Map<String, TaskState.PlanItem> map, TaskState.PlanItem candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null) {
            map.put(candidate.getId(), candidate);
            return;
        }
        var status = planRank(candidate.getStatus()) > planRank(current.getStatus())
                ? candidate.getStatus() : current.getStatus();
        var resultRef = StrUtil.isNotBlank(candidate.getResultRef())
                ? candidate.getResultRef() : current.getResultRef();
        var maxStep = Math.max(current.getMaxStep(), candidate.getMaxStep());
        var groupId = StrUtil.isNotBlank(current.getGroupId())
                ? current.getGroupId() : candidate.getGroupId();
        var dependsOn = new LinkedHashSet<>(safe(current.getDependsOn()));
        dependsOn.addAll(safe(candidate.getDependsOn()));
        map.put(candidate.getId(), TaskState.PlanItem.builder()
                .id(current.getId())
                .agent(firstNonBlank(current.getAgent(), candidate.getAgent()))
                .description(firstNonBlank(current.getDescription(), candidate.getDescription()))
                .status(status)
                .dependsOn(new ArrayList<>(dependsOn))
                .resultRef(resultRef)
                .round(current.getRound())
                .ordinal(current.getOrdinal())
                .maxStep(maxStep)
                .groupId(groupId)
                .build());
    }

    private static void putToolResult(Map<String, TaskState.ToolResultRef> map,
                                      TaskState.ToolResultRef candidate) {
        if (candidate == null) {
            return;
        }
        var key = StrUtil.isNotBlank(candidate.getStepId())
                ? candidate.getStepId()
                : StrUtil.nullToEmpty(candidate.getTool()) + "|" + StrUtil.nullToEmpty(candidate.getArtifactRef());
        var current = map.get(key);
        if (current == null || candidate.getObservedAt() >= current.getObservedAt()) {
            map.put(key, candidate);
        }
    }

    private static void mergeTodo(Map<String, TaskState.Todo> map, TaskState.Todo candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null || todoRank(candidate.getStatus()) > todoRank(current.getStatus())) {
            map.put(candidate.getId(), candidate);
        }
    }

    private static void mergeFact(Map<String, TaskState.Fact> map, TaskState.Fact candidate) {
        if (candidate == null) {
            return;
        }
        var key = StrUtil.isNotBlank(candidate.getKey())
                ? candidate.getKey() : "text:" + StrUtil.nullToEmpty(candidate.getText());
        var current = map.get(key);
        if (current == null || compareFact(candidate, current) > 0) {
            map.put(key, candidate);
        }
    }

    private static int compareFact(TaskState.Fact left, TaskState.Fact right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byConfidence = Double.compare(left.getConfidence(), right.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        var byTime = Long.compare(left.getObservedAt(), right.getObservedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getText()).compareTo(StrUtil.nullToEmpty(right.getText()));
    }

    private static void mergeEntity(Map<String, TaskState.Entity> map, TaskState.Entity candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getKey())) {
            return;
        }
        var current = map.get(candidate.getKey());
        if (current == null) {
            map.put(candidate.getKey(), candidate);
            return;
        }
        var candidateWins = compareEntity(candidate, current) > 0;
        var winner = candidateWins ? candidate : current;
        var attributes = new LinkedHashMap<>(safeMap(current.getAttributes()));
        for (var entry : safeMap(candidate.getAttributes()).entrySet()) {
            if (!attributes.containsKey(entry.getKey()) || candidateWins) {
                attributes.put(entry.getKey(), entry.getValue());
            }
        }
        var evidence = new LinkedHashSet<>(safe(current.getEvidenceRefs()));
        evidence.addAll(safe(candidate.getEvidenceRefs()));
        map.put(candidate.getKey(), TaskState.Entity.builder()
                .key(current.getKey())
                .type(winner.getType() != null ? winner.getType() : current.getType())
                .name(firstNonBlank(winner.getName(), current.getName()))
                .attributes(attributes)
                .evidenceRefs(new ArrayList<>(evidence))
                .confidence(Math.max(current.getConfidence(), candidate.getConfidence()))
                .source(compareSource(current.getSource(), candidate.getSource()))
                .firstSeenRound(Math.min(current.getFirstSeenRound(), candidate.getFirstSeenRound()))
                .updatedAt(Math.max(current.getUpdatedAt(), candidate.getUpdatedAt()))
                .build());
    }

    private static MemorySource compareSource(MemorySource left, MemorySource right) {
        return rank(right) > rank(left) ? right : left;
    }

    private static int compareEntity(TaskState.Entity left, TaskState.Entity right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byConfidence = Double.compare(left.getConfidence(), right.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        var byTime = Long.compare(left.getUpdatedAt(), right.getUpdatedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getName()).compareTo(StrUtil.nullToEmpty(right.getName()));
    }

    private CapResult<TaskState.ToolResultRef> capToolResults(Collection<TaskState.ToolResultRef> values) {
        var list = new ArrayList<>(values);
        var max = Math.max(1, props.getMaxToolResults());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(list.size() - max, list.size()));
        }
        return new CapResult<>(list, dropped);
    }

    private CapResult<TaskState.Fact> capFacts(Collection<TaskState.Fact> values) {
        var list = new ArrayList<>(values);
        list.sort(Comparator
                .comparingInt((TaskState.Fact f) -> rank(f.getSource())).reversed()
                .thenComparing(Comparator.comparingDouble(TaskState.Fact::getConfidence).reversed())
                .thenComparing(Comparator.comparingLong(TaskState.Fact::getObservedAt).reversed())
                .thenComparing(f -> StrUtil.nullToEmpty(f.getKey())));
        var max = Math.max(1, props.getMaxFacts());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(0, max));
        }
        list.sort(Comparator.comparing(f -> StrUtil.nullToEmpty(f.getKey())));
        return new CapResult<>(list, dropped);
    }

    private CapResult<TaskState.Entity> capEntities(Collection<TaskState.Entity> values) {
        var list = new ArrayList<>(values);
        list.sort(Comparator
                .comparingInt((TaskState.Entity e) -> rank(e.getSource())).reversed()
                .thenComparing(Comparator.comparingDouble(TaskState.Entity::getConfidence).reversed())
                .thenComparing(Comparator.comparingInt(
                        (TaskState.Entity e) -> size(e.getEvidenceRefs())).reversed())
                .thenComparing(e -> StrUtil.nullToEmpty(e.getKey())));
        var max = Math.max(1, props.getMaxEntities());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(0, max));
        }
        list.sort(Comparator.comparing(e -> StrUtil.nullToEmpty(e.getKey())));
        return new CapResult<>(list, dropped);
    }

    private static String buildSummary(List<String> summaries, int droppedToolResults,
                                       int droppedFacts, int droppedEntities, int maxChars) {
        var distinct = new ArrayList<String>();
        for (var summary : summaries) {
            if (StrUtil.isNotBlank(summary) && !distinct.contains(summary)) {
                distinct.add(summary);
            }
        }
        var notes = new ArrayList<String>();
        if (droppedToolResults > 0) {
            notes.add("省略 " + droppedToolResults + " 条早期工具结果");
        }
        if (droppedFacts > 0) {
            notes.add("省略 " + droppedFacts + " 条低置信事实");
        }
        if (droppedEntities > 0) {
            notes.add("省略 " + droppedEntities + " 个低置信实体");
        }
        var kept = new ArrayList<String>();
        var omittedSummaries = 0;
        for (var summary : distinct) {
            var candidate = new ArrayList<>(kept);
            candidate.add(summary);
            candidate.addAll(notes);
            if (String.join("\n", candidate).length() <= maxChars) {
                kept.add(summary);
            } else {
                omittedSummaries++;
            }
        }
        if (omittedSummaries > 0) {
            notes.add("省略 " + omittedSummaries + " 条分区摘要");
        }
        var result = new ArrayList<>(kept);
        result.addAll(notes);
        return String.join("\n", result);
    }

    private static TaskStatus toTaskStatus(PartitionStatus status) {
        if (status == null) {
            return TaskStatus.RUNNING;
        }
        return switch (status) {
            case COMPLETED -> TaskStatus.SUCCEEDED;
            case FAILED -> TaskStatus.FAILED;
            case CANCELLED -> TaskStatus.CANCELLED;
            case RUNNING -> TaskStatus.RUNNING;
        };
    }

    private static int planRank(PlanItemStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case PENDING -> 0;
            case RUNNING -> 1;
            case DONE, FAILED, CANCELLED -> 2;
        };
    }

    private static int todoRank(TodoStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case PENDING -> 0;
            case RUNNING -> 1;
            case DONE, CANCELLED -> 2;
        };
    }

    private static int rank(MemorySource source) {
        return source == null ? 0 : source.rank();
    }

    private static int size(Collection<?> values) {
        return values == null ? 0 : values.size();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static Map<String, String> safeMap(Map<String, String> values) {
        return values == null ? Map.of() : values;
    }

    private static String firstNonBlank(String first, String second) {
        return StrUtil.isNotBlank(first) ? first : second;
    }

    private record CapResult<T>(List<T> items, int dropped) {
    }
}
