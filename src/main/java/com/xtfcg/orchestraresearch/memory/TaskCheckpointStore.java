package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 任务断点检查点存储（Redis，每会话单槽）。
 * <p>
 * 键 {@code CHECKPOINT:{conversationId}}，TTL 默认 24h——过期即自然丢弃，无需清理逻辑。
 * 任何 Redis 故障只降级（断点能力失效），不影响任务本身：读写全部吞异常返回。
 */
@Slf4j
@Component
public class TaskCheckpointStore {

    static final String KEY_PREFIX = "CHECKPOINT:";

    // StringRedisTemplate：Spring Data Redis 的字符串模板，断点以 JSON 字符串存取
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Value("${xtfcg.ai.checkpoint.enabled:true}")
    private boolean enabled;
    @Value("${xtfcg.ai.checkpoint.ttl-hours:24}")
    private int ttlHours;

    public TaskCheckpointStore() {
    }

    /** 测试用：直接注入 Redis 模板（避免依赖 Spring 容器） */
    TaskCheckpointStore(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * 保存检查点（conversationId 为空或检查点为空时跳过）
     */
    public void save(String conversationId, TaskCheckpoint checkpoint) {
        if (!enabled || StrUtil.isBlank(conversationId) || checkpoint == null) {
            return;
        }
        try {
            stringRedisTemplate.opsForValue()
                    .set(KEY_PREFIX + conversationId, TaskCheckpoint.toJson(checkpoint), Duration.ofHours(ttlHours));
        } catch (Exception e) {
            log.warn("任务断点保存失败（不影响任务）: {}", e.getMessage());
        }
    }

    /**
     * 读取检查点
     *
     * @return 检查点；无断点、已关闭或读取失败时返回 null
     */
    public TaskCheckpoint find(String conversationId) {
        if (!enabled || StrUtil.isBlank(conversationId)) {
            return null;
        }
        try {
            var json = stringRedisTemplate.opsForValue().get(KEY_PREFIX + conversationId);
            return TaskCheckpoint.fromJson(json);
        } catch (Exception e) {
            log.warn("任务断点读取失败（本次无续跑注入）: {}", e.getMessage());
            return null;
        }
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setTtlHours(int ttlHours) {
        this.ttlHours = ttlHours;
    }
}
