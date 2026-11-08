package com.xtfcg.orchestraresearch.memory.lifecycle;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.MessageUtil;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * 旧 CHAT:{conversationId} 只读迁移：首次读取时把用户/助手原文导入 MEM:SESSION，旧键不删除。
 */
@Slf4j
@Component
public class LegacySessionMigrator {

    static final String LEGACY_PREFIX = "CHAT:";

    private final StringRedisTemplate redis;
    private final SessionStateStore sessionStateStore;
    private final SessionMemoryService sessionMemoryService;

    public LegacySessionMigrator(StringRedisTemplate redis,
                                 SessionStateStore sessionStateStore,
                                 SessionMemoryService sessionMemoryService) {
        this.redis = redis;
        this.sessionStateStore = sessionStateStore;
        this.sessionMemoryService = sessionMemoryService;
    }

    public void migrate(String conversationId) {
        if (StrUtil.isBlank(conversationId)
                || sessionStateStore.find(conversationId).isPresent()) {
            return;
        }
        try {
            var raws = redis.boundListOps(LEGACY_PREFIX + conversationId).range(0, -1);
            if (raws == null || raws.isEmpty()) {
                return;
            }
            var messages = new ArrayList<SessionState.RecentMessage>();
            var now = System.currentTimeMillis();
            for (var raw : raws) {
                try {
                    var message = MessageUtil.toMessage(raw);
                    var role = switch (message.getMessageType()) {
                        case USER -> MessageRole.USER;
                        case ASSISTANT -> MessageRole.ASSISTANT;
                        default -> null;
                    };
                    if (role != null && StrUtil.isNotBlank(message.getText())) {
                        messages.add(SessionState.RecentMessage.builder()
                                .role(role).text(message.getText()).at(now).build());
                    }
                } catch (RuntimeException e) {
                    log.warn("旧 CHAT 消息解析失败，跳过: {}", e.getMessage());
                }
            }
            if (!messages.isEmpty()) {
                sessionMemoryService.addTurn(conversationId,
                        messages.toArray(new SessionState.RecentMessage[0]));
                log.info("旧 CHAT 记忆迁移完成（conversationId={}, {} 条）", conversationId, messages.size());
            }
        } catch (RuntimeException e) {
            log.warn("旧 CHAT 记忆迁移失败（本次无历史）: {}", e.getMessage());
        }
    }
}
