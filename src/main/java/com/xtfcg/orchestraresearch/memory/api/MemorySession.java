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
public class MemorySession {

    private String conversationId;
    private String taskId;
    private String ownerKey;
    private String userText;
    private boolean resumed;
    @Builder.Default
    private List<String> activePartitions = new ArrayList<>();
    @Builder.Default
    private List<UserPreference> preferenceCache = new ArrayList<>();
}
