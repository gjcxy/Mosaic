package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TaskCheckpoint 单元测试：JSON 往返保真（Redis 存储的唯一序列化路径）与防污染防御。
 */
class TaskCheckpointTest {

    private static TaskCheckpoint sample() {
        var node = new TaskCheckpoint.SubTaskSnapshot();
        node.setAgent("researcherAgent");
        node.setSubTask("收集新能源汽车市场数据");
        node.setMaxStep(4);
        node.setResult("已收集：2026 年销量增长 30%");

        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("调研新能源汽车市场");
        checkpoint.setSubTaskChain(List.of(node));
        checkpoint.setExecutedIndex(1);
        checkpoint.setFinished(false);
        checkpoint.setUpdatedAt(1750000000000L);
        return checkpoint;
    }

    @Test
    void jsonRoundTripPreservesAllFields() {
        var original = sample();

        var restored = TaskCheckpoint.fromJson(TaskCheckpoint.toJson(original));

        assertThat(restored).isNotNull();
        assertThat(restored.getTargetTask()).isEqualTo("调研新能源汽车市场");
        assertThat(restored.getSubTaskChain()).hasSize(1);
        assertThat(restored.getSubTaskChain().get(0).getAgent()).isEqualTo("researcherAgent");
        assertThat(restored.getSubTaskChain().get(0).getSubTask()).isEqualTo("收集新能源汽车市场数据");
        assertThat(restored.getSubTaskChain().get(0).getMaxStep()).isEqualTo(4);
        assertThat(restored.getSubTaskChain().get(0).getResult()).isEqualTo("已收集：2026 年销量增长 30%");
        assertThat(restored.getExecutedIndex()).isEqualTo(1);
        assertThat(restored.isFinished()).isFalse();
        assertThat(restored.getUpdatedAt()).isEqualTo(1750000000000L);
    }

    @Test
    void fromJsonToleratesBlankAndGarbage() {
        // Redis 里的脏数据（手工改写/旧版本格式）不得让调用方抛异常
        assertThat(TaskCheckpoint.fromJson(null)).isNull();
        assertThat(TaskCheckpoint.fromJson("  ")).isNull();
        assertThat(TaskCheckpoint.fromJson("{not-json")).isNull();
    }
}
