package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 报告大纲章节契约：返修建议可能要求改写结构，但确定性检查要求必需章节必须存在；
 * 大纲解析后应在逐章生成前补齐缺失章节，避免整篇报告生成后才被判缺章。
 */
class WriterNodeOutlineContractTest {

    private static final String OUTLINE_WITHOUT_BACKGROUND = """
            {"title":"测试报告","sections":[
              {"heading":"执行摘要","focus":"摘要"},
              {"heading":"AI对传统程序员岗位的冲击现状与传导机制","focus":"现状"},
              {"heading":"关键发现：岗位总量收缩与AI岗位暴涨并存的结构性分化","focus":"发现一"},
              {"heading":"关键发现：为什么网上都说计算机寒冬到了","focus":"发现二"},
              {"heading":"趋势研判与程序员群体应对建议","focus":"趋势与建议"},
              {"heading":"不足与风险","focus":"风险"}
            ]}
            """;

    private static WriterNode writer(ReportProperties props) {
        var writer = new WriterNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(writer, "reportProperties", props);
        return writer;
    }

    private static List<String> headings(WriterNode.Outline outline) {
        return outline.sections().stream().map(WriterNode.OutlineSection::heading).toList();
    }

    @Test
    void parseOutlineAddsMissingRequiredSections() {
        var outline = writer(new ReportProperties()).parseOutline(OUTLINE_WITHOUT_BACKGROUND);

        assertThat(headings(outline)).containsExactly(
                "研究背景",
                "核心结论",
                "执行摘要",
                "AI对传统程序员岗位的冲击现状与传导机制",
                "关键发现：岗位总量收缩与AI岗位暴涨并存的结构性分化",
                "关键发现：为什么网上都说计算机寒冬到了",
                "趋势研判与程序员群体应对建议",
                "不足与风险");
        assertThat(outline.sections()).allMatch(section -> !section.focus().isBlank());
    }

    @Test
    void parseOutlineKeepsAliasAndKeyFindingPrefix() {
        var outline = writer(new ReportProperties()).parseOutline("""
                {"title":"测试报告","sections":[
                  {"heading":"研究背景","focus":"背景"},
                  {"heading":"结论","focus":"结论"},
                  {"heading":"关键发现：一","focus":"发现一"},
                  {"heading":"关键发现：二","focus":"发现二"},
                  {"heading":"不足与风险","focus":"风险"},
                  {"heading":"建议","focus":"建议"}
                ]}
                """);

        assertThat(headings(outline)).containsExactly(
                "研究背景", "结论", "关键发现：一", "关键发现：二", "不足与风险", "建议");
    }

    @Test
    void parseOutlineSkipsContractWhenCompletenessDisabled() {
        var props = new ReportProperties();
        props.setEnabled(false);

        var outline = writer(props).parseOutline(OUTLINE_WITHOUT_BACKGROUND);

        assertThat(headings(outline)).hasSize(6).doesNotContain("研究背景");
    }
}
