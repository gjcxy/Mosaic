package com.xtfcg.orchestraresearch.memory.api.context;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 一次上下文装配的结果，含区块、token 估算与被省略区块。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextBundle {

    @Builder.Default
    private List<ContextBlock> blocks = new ArrayList<>();
    private int estimatedTokens;
    @Builder.Default
    private List<ContextSection> omittedSections = new ArrayList<>();
}
