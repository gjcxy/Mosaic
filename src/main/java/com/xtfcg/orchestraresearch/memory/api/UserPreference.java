package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 用户偏好记录，独立于向量记忆存储。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserPreference {

    private Long id;
    private MemoryScope scope;
    private String ownerKey;
    private String prefKey;
    private String prefValue;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    private int version;
    private MemoryStatus status;
    private long validFrom;
    private long updatedAt;
    private Long deletedAt;
}
