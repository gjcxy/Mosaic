package com.xtfcg.orchestraresearch.memory.api.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 写入短期记忆的任务结束摘要。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskSummary {

    private String taskId;
    private String goal;
    private TaskStatus status;
    private String summary;
    @Builder.Default
    private List<String> artifactRefs = new ArrayList<>();
    private long endedAt;
}
