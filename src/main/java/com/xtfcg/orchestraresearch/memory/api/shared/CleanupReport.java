package com.xtfcg.orchestraresearch.memory.api.shared;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 记忆各层清理的计数报告。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CleanupReport {

    private int removedSessions;
    private int removedTasks;
    private int removedPartitions;
    private int removedEpisodic;
    private int removedAudit;
}
