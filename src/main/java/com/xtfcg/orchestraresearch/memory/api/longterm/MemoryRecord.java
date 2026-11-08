package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 长期记忆中的语义/情景记录（单表逻辑模型）。 */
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
