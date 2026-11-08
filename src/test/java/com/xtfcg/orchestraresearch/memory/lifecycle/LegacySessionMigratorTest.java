package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.MessageUtil;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.BoundListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LegacySessionMigratorTest {

    private StringRedisTemplate redis;
    private BoundListOperations<String, String> listOps;
    private SessionStateStore sessionStateStore;
    private SessionMemoryService sessionMemoryService;
    private LegacySessionMigrator migrator;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        listOps = mock(BoundListOperations.class);
        sessionStateStore = mock(SessionStateStore.class);
        sessionMemoryService = mock(SessionMemoryService.class);
        migrator = new LegacySessionMigrator(redis, sessionStateStore, sessionMemoryService);
        when(redis.boundListOps("CHAT:conv-1")).thenReturn(listOps);
    }

    @Test
    void migratesUserAndAssistantMessagesOnly() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.empty());
        when(listOps.range(0, -1)).thenReturn(List.of(
                MessageUtil.toJson(new SystemMessage("旧摘要")),
                MessageUtil.toJson(new UserMessage("上一轮问题")),
                MessageUtil.toJson(new AssistantMessage("上一轮回答"))));

        migrator.migrate("conv-1");

        var captor = ArgumentCaptor.forClass(SessionState.RecentMessage[].class);
        verify(sessionMemoryService).addTurn(eq("conv-1"), captor.capture());
        var messages = captor.getValue();
        assertThat(messages).hasSize(2);
        assertThat(messages[0].getRole().name()).isEqualTo("USER");
        assertThat(messages[0].getText()).isEqualTo("上一轮问题");
        assertThat(messages[1].getRole().name()).isEqualTo("ASSISTANT");
    }

    @Test
    void skipsWhenSessionAlreadyExistsOrNoLegacyData() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.of(
                SessionState.builder().conversationId("conv-1").build()));
        migrator.migrate("conv-1");
        verifyNoInteractions(sessionMemoryService);

        when(sessionStateStore.find("conv-2")).thenReturn(Optional.empty());
        when(redis.boundListOps("CHAT:conv-2")).thenReturn(listOps);
        when(listOps.range(0, -1)).thenReturn(List.of());
        migrator.migrate("conv-2");
        verify(sessionMemoryService, never()).addTurn(eq("conv-2"),
                any(SessionState.RecentMessage[].class));
    }

    @Test
    void redisFailureIsSwallowed() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.empty());
        when(listOps.range(0, -1)).thenThrow(new RuntimeException("redis down"));

        migrator.migrate("conv-1");

        verify(sessionMemoryService, never()).addTurn(anyString(),
                any(SessionState.RecentMessage[].class));
    }
}
