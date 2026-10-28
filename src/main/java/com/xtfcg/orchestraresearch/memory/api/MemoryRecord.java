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
public class MemoryRecord {

    private Long id;
    private MemoryRecordType recordType;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String taskId;
    private String conversationId;
    private String goal;
    private String value;
    private String summary;
    private TaskStatus outcome;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    @Builder.Default
    private List<String> artifactRefs = new ArrayList<>();
    private int version;
    private MemoryStatus status;
    private long validFrom;
    private long updatedAt;
    private Long deletedAt;
    private Long expiresAt;
}
