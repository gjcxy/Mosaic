package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
