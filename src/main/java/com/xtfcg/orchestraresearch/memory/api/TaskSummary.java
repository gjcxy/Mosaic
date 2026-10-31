package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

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
