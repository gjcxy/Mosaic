package com.xtfcg.orchestraresearch.memory.api;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.context.MemoryContextRenderer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryContextRendererTest {

    private static ContextBlock block(ContextSection section, String content) {
        return ContextBlock.builder().section(section).content(content).priority(0).build();
    }

    @Test
    void skipsTaskAndKeepsFixedOrder() {
        var bundle = ContextBundle.builder()
                .blocks(List.of(
                        block(ContextSection.TASK, "当前任务"),
                        block(ContextSection.USER_PREFERENCES, "偏好"),
                        block(ContextSection.RECENT_TURNS, "最近对话")))
                .build();

        var rendered = MemoryContextRenderer.render(bundle);

        assertThat(rendered).startsWith("[记忆上下文]")
                .contains("用户长期偏好默认生效")
                .doesNotContain("当前任务")
                .containsSubsequence("偏好", "最近对话");
    }

    @Test
    void emptyOrTaskOnlyReturnsEmpty() {
        assertThat(MemoryContextRenderer.render(null)).isEmpty();
        assertThat(MemoryContextRenderer.render(ContextBundle.builder().build())).isEmpty();
        assertThat(MemoryContextRenderer.render(ContextBundle.builder()
                .blocks(List.of(block(ContextSection.TASK, "当前任务"))).build())).isEmpty();
    }
}
