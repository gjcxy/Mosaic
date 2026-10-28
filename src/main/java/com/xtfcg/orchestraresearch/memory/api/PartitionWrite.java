package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartitionWrite {

    private String writeId;
    private String taskId;
    private String groupId;
    private long seq;
    private PartialTaskState partial;
    private long observedAt;
}
