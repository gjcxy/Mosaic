package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 长期记忆召回请求：types 为空表示语义+情景；topK/minScore/maxChars 非正时用配置默认值。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallQuery {

    private String query;
    private String conversationId;
    @Builder.Default
    private List<MemoryType> types = new ArrayList<>();
    private int topK;
    private double minScore;
    private int maxChars;
}
