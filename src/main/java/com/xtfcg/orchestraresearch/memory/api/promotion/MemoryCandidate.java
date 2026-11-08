package com.xtfcg.orchestraresearch.memory.api.promotion;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 待准入的记忆候选，由规则或模型提取产生。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryCandidate {

    private String candidateId;
    private MemoryType type;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String value;
    private String summary;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    private boolean temporary;
    private long observedAt;
    private String originTaskId;
    private String originConversationId;
    /** 服务端解析的归属用户；GLOBAL 偏好写入口径，调用方自报无效。 */
    private String userId;
}
