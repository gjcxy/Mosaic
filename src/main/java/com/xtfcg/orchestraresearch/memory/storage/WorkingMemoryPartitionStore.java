package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionKey;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 工作记忆分区存储：单写者、seq 单调、writeId 幂等；Redis 故障只降级。
 */
@Slf4j
@Component
public class WorkingMemoryPartitionStore {

    static final String KEY_PREFIX = "MEM:WORKING:";
    static final String WRITE_PREFIX = "MEM:WORKING:WRITES:";

    private final StringRedisTemplate redis;
    private final WorkingMemoryProperties props;

    public WorkingMemoryPartitionStore(StringRedisTemplate redis, WorkingMemoryProperties props) {
        this.redis = redis;
        this.props = props;
    }

    public void save(GroupPartition partition) {
        if (partition == null || partition.getIdentity() == null) {
            return;
        }
        var taskId = partition.getIdentity().getTaskId();
        var groupId = partition.getIdentity().getGroupId();
        if (StrUtil.isBlank(taskId) || StrUtil.isBlank(groupId)) {
            return;
        }
        try {
            redis.opsForValue().set(key(taskId, groupId), JSONUtil.toJsonStr(partition), ttl());
        } catch (Exception e) {
            log.warn("工作记忆分区保存失败（不影响任务）: {}", e.getMessage());
        }
    }

    public Optional<GroupPartition> find(PartitionKey key) {
        if (key == null || !key.isValid()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(parse(redis.opsForValue().get(key(key.taskId(), key.groupId()))));
        } catch (Exception e) {
            log.warn("工作记忆分区读取失败（降级为空）: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public List<GroupPartition> findAll(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return List.of();
        }
        try {
            Set<String> keys = redis.keys(KEY_PREFIX + taskId + ":*");
            if (keys == null || keys.isEmpty()) {
                return List.of();
            }
            var result = new ArrayList<GroupPartition>();
            for (String key : keys) {
                if (key.startsWith(WRITE_PREFIX)) {
                    continue;
                }
                var partition = parse(redis.opsForValue().get(key));
                if (partition != null) {
                    result.add(partition);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("工作记忆分区列表读取失败（降级为空）: {}", e.getMessage());
            return List.of();
        }
    }

    public AppendResult append(PartitionWrite write, GroupPartition partition) {
        if (write == null || partition == null || StrUtil.isBlank(write.getWriteId())
                || StrUtil.isBlank(write.getTaskId()) || StrUtil.isBlank(write.getGroupId())) {
            return AppendResult.FAILED;
        }
        var writeKey = writeKey(write.getTaskId(), write.getGroupId());
        var claimed = false;
        try {
            Long added = redis.opsForSet().add(writeKey, write.getWriteId());
            if (added == null) {
                return AppendResult.FAILED;
            }
            claimed = added == 1L;
            // 读取当前分区放在幂等判定之前：Redis 故障统一降级为 FAILED
            var current = parse(redis.opsForValue().get(key(write.getTaskId(), write.getGroupId())));
            if (!claimed) {
                return AppendResult.DUPLICATE;
            }
            if (current != null && current.getSeq() >= write.getSeq()) {
                redis.opsForSet().remove(writeKey, write.getWriteId());
                claimed = false;
                return AppendResult.STALE;
            }
            redis.opsForValue().set(key(write.getTaskId(), write.getGroupId()),
                    JSONUtil.toJsonStr(partition), ttl());
            try {
                redis.expire(writeKey, ttl());
            } catch (Exception e) {
                log.warn("工作记忆写幂等集合 TTL 设置失败（不影响本次写入）: {}", e.getMessage());
            }
            return AppendResult.APPLIED;
        } catch (Exception e) {
            if (claimed) {
                try {
                    redis.opsForSet().remove(writeKey, write.getWriteId());
                } catch (Exception ignored) {
                    // 移除失败时留着 writeId，最多让本次写入在 TTL 内被当成重复；不抛出
                }
            }
            log.warn("工作记忆分区写入失败（不影响任务）: {}", e.getMessage());
            return AppendResult.FAILED;
        }
    }

    public void deleteAll(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return;
        }
        try {
            var keys = new java.util.LinkedHashSet<String>();
            var partitionKeys = redis.keys(KEY_PREFIX + taskId + ":*");
            if (partitionKeys != null) {
                keys.addAll(partitionKeys);
            }
            var writeKeys = redis.keys(WRITE_PREFIX + taskId + ":*");
            if (writeKeys != null) {
                keys.addAll(writeKeys);
            }
            if (!keys.isEmpty()) {
                redis.delete(keys);
            }
        } catch (Exception e) {
            log.warn("工作记忆分区清理失败: {}", e.getMessage());
        }
    }

    public int count(String taskId) {
        return findAll(taskId).size();
    }

    private String key(String taskId, String groupId) {
        return KEY_PREFIX + taskId + ":" + groupId;
    }

    private String writeKey(String taskId, String groupId) {
        return WRITE_PREFIX + taskId + ":" + groupId;
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, props.getPartitionTtlHours()));
    }

    private static GroupPartition parse(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, GroupPartition.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
