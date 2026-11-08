package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionKey;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkingMemoryPartitionStoreTest {

    private static final String TASK = "task-1";
    private static final String GROUP = "solo#0";

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SetOperations<String, String> setOps;
    private WorkingMemoryPartitionStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        setOps = mock(SetOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForSet()).thenReturn(setOps);

        var props = new WorkingMemoryProperties();
        props.setPartitionTtlHours(24);
        store = new WorkingMemoryPartitionStore(redis, props);
    }

    private static GroupPartition partition(long seq) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId(TASK).groupId(GROUP).build())
                .batchId("batch-1")
                .ordinal(1)
                .writer("researcherAgent")
                .round(2)
                .seq(seq)
                .status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("调研新能源汽车").build())
                .updatedAt(10L)
                .build();
    }

    private static PartitionWrite write(String writeId, long seq) {
        return PartitionWrite.builder()
                .writeId(writeId)
                .taskId(TASK)
                .groupId(GROUP)
                .seq(seq)
                .partial(PartialTaskState.builder().rollingSummary("采集完成").build())
                .observedAt(11L)
                .build();
    }

    @Test
    void saveUsesPartitionKeyAndTtl() {
        store.save(partition(1));

        var jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("MEM:WORKING:" + TASK + ":" + GROUP), jsonCaptor.capture(),
                eq(Duration.ofHours(24)));
        assertThat(jsonCaptor.getValue()).startsWith("{").contains("调研新能源汽车");
    }

    @Test
    void findParsesJsonAndToleratesGarbage() {
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));
        assertThat(store.find(new PartitionKey(TASK, GROUP))).isPresent();

        when(valueOps.get("MEM:WORKING:" + TASK + ":bad")).thenReturn("{not-json");
        assertThat(store.find(new PartitionKey(TASK, "bad"))).isEmpty();
    }

    @Test
    void findAllSkipsWriteIdKeysAndBadJson() {
        when(redis.keys("MEM:WORKING:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:" + TASK + ":" + GROUP,
                        "MEM:WORKING:WRITES:" + TASK + ":" + GROUP,
                        "MEM:WORKING:" + TASK + ":bad"));
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));
        when(valueOps.get("MEM:WORKING:" + TASK + ":bad")).thenReturn("{not-json");

        var all = store.findAll(TASK);

        assertThat(all).hasSize(1);
        assertThat(all.get(0).getIdentity().getGroupId()).isEqualTo(GROUP);
    }

    @Test
    void appendAppliesNewWrite() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(1L);
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));

        var result = store.append(write("w-2", 2), partition(2));

        assertThat(result).isEqualTo(AppendResult.APPLIED);
        verify(valueOps).set(eq("MEM:WORKING:" + TASK + ":" + GROUP), anyString(), any(Duration.class));
        verify(redis).expire(eq("MEM:WORKING:WRITES:" + TASK + ":" + GROUP), any(Duration.class));
    }

    @Test
    void appendDuplicateWriteIdIsIgnored() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(0L);

        var result = store.append(write("w-1", 2), partition(2));

        assertThat(result).isEqualTo(AppendResult.DUPLICATE);
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void appendStaleSeqIsRejectedAndWriteIdReleased() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(1L);
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(5)));

        var result = store.append(write("w-5", 5), partition(5));

        assertThat(result).isEqualTo(AppendResult.STALE);
        verify(setOps).remove("MEM:WORKING:WRITES:" + TASK + ":" + GROUP, "w-5");
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void deleteAllRemovesPartitionAndWriteKeys() {
        when(redis.keys("MEM:WORKING:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:" + TASK + ":" + GROUP));
        when(redis.keys("MEM:WORKING:WRITES:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:WRITES:" + TASK + ":" + GROUP));

        store.deleteAll(TASK);

        verify(redis).delete(Set.of("MEM:WORKING:" + TASK + ":" + GROUP,
                "MEM:WORKING:WRITES:" + TASK + ":" + GROUP));
    }

    @Test
    void redisFailureDegradesSilently() {
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(redis.keys(anyString())).thenThrow(new RuntimeException("redis down"));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));

        store.save(partition(1));
        assertThat(store.find(new PartitionKey(TASK, GROUP))).isEmpty();
        assertThat(store.findAll(TASK)).isEmpty();
        assertThat(store.append(write("w-1", 2), partition(2))).isEqualTo(AppendResult.FAILED);
    }
}
