package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PartialTaskStateAccumulatorTest {

    private final WorkingMemoryProperties props = new WorkingMemoryProperties();

    @Test
    void nullBaseReturnsDelta() {
        var delta = PartialTaskState.builder().goal("目标").build();

        var result = PartialTaskStateAccumulator.accumulate(null, delta, props);

        assertThat(result.getGoal()).isEqualTo("目标");
    }

    @Test
    void goalKeepsFirstNonBlank() {
        var base = PartialTaskState.builder().goal("原始目标").build();
        var delta = PartialTaskState.builder().goal("新目标").build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getGoal()).isEqualTo("原始目标");
    }

    @Test
    void listsAccumulateAndDropExactDuplicates() {
        var constraint = TaskState.Constraint.builder().id("c1").text("用中文").build();
        var base = PartialTaskState.builder().constraintsAdd(List.of(constraint)).build();
        var delta = PartialTaskState.builder()
                .constraintsAdd(List.of(constraint))
                .openQuestionsAdd(List.of("补贴是否延续？"))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getConstraintsAdd()).hasSize(1);
        assertThat(result.getOpenQuestionsAdd()).containsExactly("补贴是否延续？");
    }

    @Test
    void latestRollingSummaryWins() {
        var base = PartialTaskState.builder().rollingSummary("旧摘要").build();
        var delta = PartialTaskState.builder().rollingSummary("新摘要").build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getRollingSummary()).isEqualTo("新摘要");
    }

    @Test
    void toolResultsAreCappedToLastN() {
        props.setMaxToolResults(2);
        var base = PartialTaskState.builder()
                .toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s1").build(),
                        TaskState.ToolResultRef.builder().stepId("s2").build()))
                .build();
        var delta = PartialTaskState.builder()
                .toolResultsAdd(List.of(TaskState.ToolResultRef.builder().stepId("s3").build()))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getToolResultsAdd())
                .extracting(TaskState.ToolResultRef::getStepId)
                .containsExactly("s2", "s3");
    }

    @Test
    void factsAndEntitiesAreCapped() {
        props.setMaxFacts(1);
        props.setMaxEntities(1);
        var base = PartialTaskState.builder()
                .factsAdd(List.of(
                        TaskState.Fact.builder().key("f1").text("a").build(),
                        TaskState.Fact.builder().key("f2").text("b").build()))
                .entitiesUpsert(List.of(
                        TaskState.Entity.builder().key("e1").build(),
                        TaskState.Entity.builder().key("e2").build()))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, null, props);

        assertThat(result.getFactsAdd()).extracting(TaskState.Fact::getKey).containsExactly("f2");
        assertThat(result.getEntitiesUpsert()).extracting(TaskState.Entity::getKey).containsExactly("e2");
    }
}
