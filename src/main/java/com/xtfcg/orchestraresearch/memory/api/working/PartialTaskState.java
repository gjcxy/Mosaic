package com.xtfcg.orchestraresearch.memory.api.working;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 工作记忆分区的增量状态补丁。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartialTaskState {

    private String goal;
    @Builder.Default
    private List<TaskState.Constraint> constraintsAdd = new ArrayList<>();
    @Builder.Default
    private List<String> constraintsRemove = new ArrayList<>();
    @Builder.Default
    private List<TaskState.PlanItem> planUpsert = new ArrayList<>();
    @Builder.Default
    private List<TaskState.ToolResultRef> toolResultsAdd = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Todo> todosUpsert = new ArrayList<>();
    @Builder.Default
    private List<String> todosRemove = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Fact> factsAdd = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Entity> entitiesUpsert = new ArrayList<>();
    @Builder.Default
    private List<String> openQuestionsAdd = new ArrayList<>();
    @Builder.Default
    private List<String> resolveQuestions = new ArrayList<>();
    private String rollingSummary;
}
