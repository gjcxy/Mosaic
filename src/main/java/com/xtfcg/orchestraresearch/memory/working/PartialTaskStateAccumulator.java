package com.xtfcg.orchestraresearch.memory.working;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 同一分区内多次 append 的增量累积：只拼接/去重，不做跨分区裁决。
 */
public final class PartialTaskStateAccumulator {

    private PartialTaskStateAccumulator() {
    }

    public static PartialTaskState accumulate(PartialTaskState base, PartialTaskState delta,
                                              WorkingMemoryProperties props) {
        var left = base == null ? new PartialTaskState() : base;
        if (delta == null) {
            return copy(left, props);
        }
        return PartialTaskState.builder()
                .goal(firstNonBlank(left.getGoal(), delta.getGoal()))
                .constraintsAdd(concatDistinct(left.getConstraintsAdd(), delta.getConstraintsAdd()))
                .constraintsRemove(concatDistinct(left.getConstraintsRemove(), delta.getConstraintsRemove()))
                .planUpsert(concatDistinct(left.getPlanUpsert(), delta.getPlanUpsert()))
                .toolResultsAdd(capLast(concatDistinct(left.getToolResultsAdd(), delta.getToolResultsAdd()),
                        props.getMaxToolResults()))
                .todosUpsert(concatDistinct(left.getTodosUpsert(), delta.getTodosUpsert()))
                .todosRemove(concatDistinct(left.getTodosRemove(), delta.getTodosRemove()))
                .factsAdd(capLast(concatDistinct(left.getFactsAdd(), delta.getFactsAdd()),
                        props.getMaxFacts()))
                .entitiesUpsert(capLast(concatDistinct(left.getEntitiesUpsert(), delta.getEntitiesUpsert()),
                        props.getMaxEntities()))
                .openQuestionsAdd(concatDistinct(left.getOpenQuestionsAdd(), delta.getOpenQuestionsAdd()))
                .resolveQuestions(concatDistinct(left.getResolveQuestions(), delta.getResolveQuestions()))
                .rollingSummary(firstNonBlank(delta.getRollingSummary(), left.getRollingSummary()))
                .build();
    }

    private static PartialTaskState copy(PartialTaskState source, WorkingMemoryProperties props) {
        return PartialTaskState.builder()
                .goal(source.getGoal())
                .constraintsAdd(new ArrayList<>(safe(source.getConstraintsAdd())))
                .constraintsRemove(new ArrayList<>(safe(source.getConstraintsRemove())))
                .planUpsert(new ArrayList<>(safe(source.getPlanUpsert())))
                .toolResultsAdd(capLast(new ArrayList<>(safe(source.getToolResultsAdd())),
                        props.getMaxToolResults()))
                .todosUpsert(new ArrayList<>(safe(source.getTodosUpsert())))
                .todosRemove(new ArrayList<>(safe(source.getTodosRemove())))
                .factsAdd(capLast(new ArrayList<>(safe(source.getFactsAdd())),
                        props.getMaxFacts()))
                .entitiesUpsert(capLast(new ArrayList<>(safe(source.getEntitiesUpsert())),
                        props.getMaxEntities()))
                .openQuestionsAdd(new ArrayList<>(safe(source.getOpenQuestionsAdd())))
                .resolveQuestions(new ArrayList<>(safe(source.getResolveQuestions())))
                .rollingSummary(source.getRollingSummary())
                .build();
    }

    private static <T> List<T> concatDistinct(List<T> left, List<T> right) {
        var set = new LinkedHashSet<T>();
        addAll(set, left);
        addAll(set, right);
        return new ArrayList<>(set);
    }

    private static <T> void addAll(LinkedHashSet<T> set, List<T> values) {
        if (values == null) {
            return;
        }
        for (T value : values) {
            if (value != null) {
                set.add(value);
            }
        }
    }

    private static <T> List<T> capLast(List<T> values, int max) {
        if (max <= 0 || values.size() <= max) {
            return values;
        }
        return new ArrayList<>(values.subList(values.size() - max, values.size()));
    }

    private static String firstNonBlank(String first, String second) {
        return StrUtil.isNotBlank(first) ? first : second;
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
