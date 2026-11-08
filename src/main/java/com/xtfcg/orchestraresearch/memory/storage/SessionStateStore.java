package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 会话状态存储：单键 JSON + 滑动 TTL；Redis 故障只降级。
 */
@Slf4j
@Component
public class SessionStateStore {

    static final String KEY_PREFIX = "MEM:SESSION:";

    private final StringRedisTemplate redis;
    private final SessionMemoryProperties props;

    public SessionStateStore(StringRedisTemplate redis, SessionMemoryProperties props) {
        this.redis = redis;
        this.props = props;
    }

    public Optional<SessionState> find(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return Optional.empty();
        }
        try {
            var state = parse(redis.opsForValue().get(key(conversationId)));
            if (state == null
                    || !MemorySchemaVersion.CURRENT.equals(state.getSchemaVersion())
                    || !conversationId.equals(state.getConversationId())
                    || isExpired(state)) {
                return Optional.empty();
            }
            return Optional.of(state);
        } catch (Exception e) {
            log.warn("会话状态读取失败（降级为空）: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void save(SessionState state) {
        if (state == null || StrUtil.isBlank(state.getConversationId())) {
            return;
        }
        try {
            redis.opsForValue().set(key(state.getConversationId()),
                    JSONUtil.toJsonStr(state), ttl());
        } catch (Exception e) {
            log.warn("会话状态保存失败（不影响任务）: {}", e.getMessage());
        }
    }

    public void delete(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }
        try {
            redis.delete(key(conversationId));
        } catch (Exception e) {
            log.warn("会话状态删除失败: {}", e.getMessage());
        }
    }

    /**
     * 清理过期/损坏/版本不兼容的会话键。
     *
     * @return 删除的键数量；Redis 故障时返回已删除数量并告警
     */
    public int cleanup() {
        var removed = 0;
        try {
            var keys = redis.keys(KEY_PREFIX + "*");
            if (keys == null || keys.isEmpty()) {
                return 0;
            }
            for (String key : keys) {
                var raw = redis.opsForValue().get(key);
                if (raw == null) {
                    continue;
                }
                var state = parse(raw);
                if (state == null
                        || !MemorySchemaVersion.CURRENT.equals(state.getSchemaVersion())
                        || !key.equals(KEY_PREFIX + state.getConversationId())
                        || isExpired(state)) {
                    redis.delete(key);
                    removed++;
                }
            }
        } catch (Exception e) {
            log.warn("会话状态清理失败（下轮再试）: {}", e.getMessage());
        }
        return removed;
    }

    private static boolean isExpired(SessionState state) {
        return state.getExpiresAt() > 0 && state.getExpiresAt() <= System.currentTimeMillis();
    }

    private String key(String conversationId) {
        return KEY_PREFIX + conversationId;
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, props.getTtlHours()));
    }

    private static SessionState parse(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, SessionState.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
