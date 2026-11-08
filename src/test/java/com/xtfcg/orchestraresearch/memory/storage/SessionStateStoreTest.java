package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionStateStoreTest {

    private static final String CONV = "conv-1";
    private static final String KEY = "MEM:SESSION:" + CONV;

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SessionStateStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        var props = new SessionMemoryProperties();
        props.setTtlHours(168);
        store = new SessionStateStore(redis, props);
    }

    private static SessionState state() {
        return SessionState.builder()
                .conversationId(CONV)
                .rollingSummary("旧摘要")
                .updatedAt(1L)
                .expiresAt(System.currentTimeMillis() + 60_000)
                .build();
    }

    @Test
    void saveUsesSessionKeyAndSlidingTtl() {
        store.save(state());

        var captor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq(KEY), captor.capture(), eq(Duration.ofHours(168)));
        assertThat(captor.getValue()).startsWith("{").contains("conv-1").contains("旧摘要");
    }

    @Test
    void findParsesJsonAndRejectsBadData() {
        when(valueOps.get(KEY)).thenReturn(JSONUtil.toJsonStr(state()));
        assertThat(store.find(CONV)).isPresent();

        when(valueOps.get("MEM:SESSION:bad-json")).thenReturn("{not-json");
        assertThat(store.find("bad-json")).isEmpty();

        var incompatible = SessionState.builder()
                .conversationId("bad-schema").schemaVersion("999").build();
        when(valueOps.get("MEM:SESSION:bad-schema")).thenReturn(JSONUtil.toJsonStr(incompatible));
        assertThat(store.find("bad-schema")).isEmpty();

        var mismatched = SessionState.builder().conversationId("other").build();
        when(valueOps.get("MEM:SESSION:mismatch")).thenReturn(JSONUtil.toJsonStr(mismatched));
        assertThat(store.find("mismatch")).isEmpty();

        var expired = SessionState.builder().conversationId("expired")
                .expiresAt(System.currentTimeMillis() - 1).build();
        when(valueOps.get("MEM:SESSION:expired")).thenReturn(JSONUtil.toJsonStr(expired));
        assertThat(store.find("expired")).isEmpty();
    }

    @Test
    void deleteRemovesSessionKey() {
        store.delete(CONV);

        verify(redis).delete(KEY);
    }

    @Test
    void cleanupRemovesExpiredMalformedAndIncompatibleEntries() {
        var valid = state();
        var expired = SessionState.builder().conversationId("expired")
                .expiresAt(System.currentTimeMillis() - 1).build();
        var incompatible = SessionState.builder()
                .conversationId("bad-schema").schemaVersion("999").build();
        when(redis.keys("MEM:SESSION:*")).thenReturn(Set.of(
                "MEM:SESSION:conv-1", "MEM:SESSION:expired", "MEM:SESSION:bad-json",
                "MEM:SESSION:bad-schema"));
        when(valueOps.get("MEM:SESSION:conv-1")).thenReturn(JSONUtil.toJsonStr(valid));
        when(valueOps.get("MEM:SESSION:expired")).thenReturn(JSONUtil.toJsonStr(expired));
        when(valueOps.get("MEM:SESSION:bad-json")).thenReturn("{not-json");
        when(valueOps.get("MEM:SESSION:bad-schema")).thenReturn(JSONUtil.toJsonStr(incompatible));

        assertThat(store.cleanup()).isEqualTo(3);

        verify(redis, never()).delete("MEM:SESSION:conv-1");
        verify(redis).delete("MEM:SESSION:expired");
        verify(redis).delete("MEM:SESSION:bad-json");
        verify(redis).delete("MEM:SESSION:bad-schema");
    }

    @Test
    void redisFailureDegradesSilently() {
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        when(redis.keys(anyString())).thenThrow(new RuntimeException("redis down"));
        doThrow(new RuntimeException("redis down")).when(redis).delete(anyString());

        store.save(state());
        assertThat(store.find(CONV)).isEmpty();
        assertThat(store.cleanup()).isZero();
        store.delete(CONV);
    }
}
