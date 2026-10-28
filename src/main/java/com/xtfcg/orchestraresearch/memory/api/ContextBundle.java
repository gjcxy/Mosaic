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
public class ContextBundle {

    @Builder.Default
    private List<ContextBlock> blocks = new ArrayList<>();
    private int estimatedTokens;
    @Builder.Default
    private List<ContextSection> omittedSections = new ArrayList<>();
}
