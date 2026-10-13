package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TaskCheckpointStore 单元测试（mock StringRedisTemplate，不连 Redis）：
 * 键前缀与 TTL、JSON 往返、防污染防御（null conversationId / null 检查点）、Redis 故障降级。
 */
class TaskCheckpointStoreTest {

    private static final String CONV = "conv-1";

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private TaskCheckpointStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        store = new TaskCheckpointStore(redisTemplate);
        store.setEnabled(true);
        store.setTtlHours(24);
    }

    private static TaskCheckpoint checkpoint() {
        var node = new TaskCheckpoint.SubTaskSnapshot();
        node.setAgent("researcherAgent");
        node.setSubTask("收集数据");
        node.setResult("部分完成");

        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("调研新能源汽车市场");
        checkpoint.setSubTaskChain(List.of(node));
        checkpoint.setExecutedIndex(0);
        checkpoint.setUpdatedAt(1750000000000L);
        return checkpoint;
    }

    @Test
    void savedUnderCheckpointKeyWithTtl() {
        store.save(CONV, checkpoint());

        var jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("CHECKPOINT:" + CONV), jsonCaptor.capture(), eq(Duration.ofHours(24)));
        // 正文进 Redis 的应是 JSON（可跨版本演进），不是 toString 产物
        assertThat(jsonCaptor.getValue()).startsWith("{").contains("调研新能源汽车市场");
    }

    @Test
    void findReturnsParsedCheckpoint() {
        when(valueOps.get("CHECKPOINT:" + CONV)).thenReturn(TaskCheckpoint.toJson(checkpoint()));

        var found = store.find(CONV);

        assertThat(found).isNotNull();
        assertThat(found.getTargetTask()).isEqualTo("调研新能源汽车市场");
        assertThat(found.getSubTaskChain()).hasSize(1);
        assertThat(found.getSubTaskChain().get(0).getSubTask()).isEqualTo("收集数据");
    }

    @Test
    void saveAndFindSkipNullArguments() {
        store.save(null, checkpoint());
        store.save(CONV, (TaskCheckpoint) null);
        assertThat(store.find(null)).isNull();

        org.mockito.Mockito.verifyNoInteractions(valueOps);
    }

    @Test
    void pendingCheckpointIsReadable() {
        // 中断保存（finished=false）的检查点必须能读回：这是续跑注入的数据源
        var pending = checkpoint();
        pending.setFinished(false);
        when(valueOps.get("CHECKPOINT:" + CONV)).thenReturn(TaskCheckpoint.toJson(pending));

        var found = store.find(CONV);

        assertThat(found).isNotNull();
        assertThat(found.isFinished()).isFalse();
    }

    @Test
    void redisFailureDegradesSilently() {
        // set 是 void 方法：用 doThrow 形式（when(...) 需要非 void 返回值）
        org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), org.mockito.ArgumentMatchers.any(Duration.class));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));

        store.save(CONV, checkpoint());
        assertThat(store.find(CONV)).isNull();
        // 不抛出即通过：Redis 故障只降级（断点能力失效），不影响任务本身
    }

    @Test
    void saveCheckpointSkippedWhenNoConversationId() {
        store.save(null, checkpoint());

        org.mockito.Mockito.verifyNoInteractions(valueOps);
    }

    @Test
    void disabledStoreSkipsRedis() {
        store.setEnabled(false);

        store.save(CONV, checkpoint());

        assertThat(store.find(CONV)).isNull();
        org.mockito.Mockito.verifyNoInteractions(valueOps);
    }
}
