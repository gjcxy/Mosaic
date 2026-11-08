package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.CleanupReport;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** 默认保留期清理：删除过期情景记忆与审计行，清理动作本身写 PURGE 审计。 */
@Slf4j
@Service
public class DefaultLongTermMaintenanceService implements LongTermMaintenanceService {

    private final LongTermMemoryStore store;
    private final LongTermMemoryProperties props;

    public DefaultLongTermMaintenanceService(LongTermMemoryStore store,
                                             LongTermMemoryProperties props) {
        this.store = store;
        this.props = props;
    }

    @Override
    public CleanupReport cleanup() {
        if (!store.isAvailable()) {
            return CleanupReport.builder().build();
        }
        var now = System.currentTimeMillis();
        var removedEpisodic = 0;
        var removedAudit = 0;
        if (props.getEpisodicRetentionDays() > 0) {
            try {
                removedEpisodic = store.purgeExpiredEpisodic(
                        now - Duration.ofDays(props.getEpisodicRetentionDays()).toMillis());
            } catch (RuntimeException e) {
                log.warn("过期情景记忆清理失败: {}", e.getMessage());
            }
        }
        if (props.getAuditRetentionDays() > 0) {
            try {
                removedAudit = store.purgeExpiredAudit(
                        now - Duration.ofDays(props.getAuditRetentionDays()).toMillis());
            } catch (RuntimeException e) {
                log.warn("过期审计清理失败: {}", e.getMessage());
            }
        }
        return CleanupReport.builder()
                .removedEpisodic(removedEpisodic)
                .removedAudit(removedAudit)
                .build();
    }
}
