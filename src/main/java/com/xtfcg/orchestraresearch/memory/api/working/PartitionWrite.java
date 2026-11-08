package com.xtfcg.orchestraresearch.memory.api.working;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 一次分区增量写入请求，带幂等键与序号。 */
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
