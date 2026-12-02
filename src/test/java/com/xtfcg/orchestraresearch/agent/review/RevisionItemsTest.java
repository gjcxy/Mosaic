package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 结构化返修项：从 writerAgent 子任务的 REVISION_ITEMS 块解析 must_keep / must_change，
 * 供 Writer 门禁逐条机械校验；缺失或损坏时按无结构化项处理（向后兼容）。
 */
class RevisionItemsTest {

    private static final String TASK = """
            第2轮返修：按审核建议修改报告。
            REVISION_ITEMS:
            [{"id":"R1","type":"must_keep","target":"evidence_table","instruction":"保留独立证据强度列"},
             {"id":"R2","type":"must_change","target":"核心结论","instruction":"分点回答用户两问"}]
            """;

    @Test
    void parsesItemsAndMustKeep() {
        var items = RevisionItems.parse(TASK);

        assertThat(items.all()).hasSize(2);
        assertThat(items.mustKeep()).extracting(RevisionItem::id).containsExactly("R1");
        assertThat(items.requiresEvidenceTable()).isTrue();
    }

    @Test
    void parsesItemsFromReviewerJsonWithoutMarker() {
        var reviewerJson = "{\"quality_check\":{\"passed\":false},\"action\":[{\"revision_items\":["
                + "{\"id\":\"R1\",\"type\":\"must_keep\",\"target\":\"evidence_table\","
                + "\"instruction\":\"保留证据强度列\"}]}]}";

        var items = RevisionItems.parse(reviewerJson);

        assertThat(items.mustKeep()).extracting(RevisionItem::id).containsExactly("R1");
        assertThat(items.requiresEvidenceTable()).isTrue();
    }

    @Test
    void missingMarkerReturnsEmpty() {
        assertThat(RevisionItems.parse("普通任务，没有结构化返修项").isEmpty()).isTrue();
    }

    @Test
    void malformedJsonReturnsEmpty() {
        assertThat(RevisionItems.parse("REVISION_ITEMS:\n[not-json").isEmpty()).isTrue();
    }

    @Test
    void detectsSourceLinkRequirement() {
        var items = RevisionItems.parse("""
                REVISION_ITEMS:
                [{"id":"R3","type":"must_keep","target":"source_links","instruction":"保留可点击来源"}]
                """);

        assertThat(items.requiresSourceLinks()).isTrue();
    }

    @Test
    void ignoresItemsWithoutTarget() {
        var items = RevisionItems.parse("""
                REVISION_ITEMS:
                [{"id":"R4","type":"must_keep","instruction":"没有 target"}]
                """);

        assertThat(items.all()).isEmpty();
    }
}
