package com.xtfcg.orchestraresearch.memory.api.longterm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 召回结果：omitted 表示因 maxChars 裁剪过内容；degraded 表示嵌入/存储不可用。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallResult {

    @Builder.Default
    private List<RecallHit> hits = new ArrayList<>();
    private boolean omitted;
    private boolean degraded;
}
