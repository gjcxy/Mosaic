package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContextBundleJsonTest {

    @Test
    void jsonRoundTripPreservesBlocksAndOmissions() {
        var original = ContextBundle.builder()
                .blocks(List.of(
                        ContextBlock.builder()
                                .section(ContextSection.TASK)
                                .priority(100)
                                .content("调研新能源汽车市场")
                                .provenance(ContextBlock.Provenance.builder()
                                        .layer("TASK").id("task-1").timestamp(1L).source("user").build())
                                .build(),
                        ContextBlock.builder()
                                .section(ContextSection.USER_PREFERENCES)
                                .priority(95)
                                .content("报告语言：中文")
                                .provenance(ContextBlock.Provenance.builder()
                                        .layer("PREFERENCE").id("pref-1").timestamp(2L).source("USER_EXPLICIT").build())
                                .build()))
                .estimatedTokens(120)
                .omittedSections(List.of(ContextSection.LONG_TERM_EPISODIC))
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), ContextBundle.class);

        assertThat(restored.getBlocks()).hasSize(2);
        assertThat(restored.getBlocks().get(0).getSection()).isEqualTo(ContextSection.TASK);
        assertThat(restored.getBlocks().get(0).getPriority()).isEqualTo(100);
        assertThat(restored.getBlocks().get(0).getProvenance().getLayer()).isEqualTo("TASK");
        assertThat(restored.getBlocks().get(1).getSection()).isEqualTo(ContextSection.USER_PREFERENCES);
        assertThat(restored.getEstimatedTokens()).isEqualTo(120);
        assertThat(restored.getOmittedSections()).containsExactly(ContextSection.LONG_TERM_EPISODIC);
    }
}
