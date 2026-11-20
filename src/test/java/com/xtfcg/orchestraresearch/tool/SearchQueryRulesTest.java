package com.xtfcg.orchestraresearch.tool;

import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 搜索 query 词数规则：≤8 词单条，9-16 拆 2 条，17-24 拆 3 条，最多 3 条且不丢词。
 */
class SearchQueryRulesTest {

    @Test
    void eightKeywordsStayAsOneQuery() {
        var query = "a b c d e f g h";

        assertThat(SearchQueryRules.effectiveQueries(query)).containsExactly(query);
    }

    @Test
    void nineKeywordsSplitIntoTwoQueries() {
        var queries = SearchQueryRules.effectiveQueries("a b c d e f g h i");

        assertThat(queries).hasSize(2);
        assertThat(queries).allSatisfy(q -> assertThat(keywords(q)).hasSizeLessThanOrEqualTo(8));
        assertThat(String.join(" ", queries)).isEqualTo("a b c d e f g h i");
    }

    @Test
    void fifteenKeywordsSplitIntoTwoQueriesWithoutExceedingEight() {
        var queries = SearchQueryRules.effectiveQueries(words(15));

        assertThat(queries).containsExactly(
                "w1 w2 w3 w4 w5 w6 w7 w8", "w9 w10 w11 w12 w13 w14 w15");
    }

    @Test
    void sixteenKeywordsSplitIntoTwoBalancedQueries() {
        var queries = SearchQueryRules.effectiveQueries(words(16));

        assertThat(queries).containsExactly(
                "w1 w2 w3 w4 w5 w6 w7 w8", "w9 w10 w11 w12 w13 w14 w15 w16");
    }

    @Test
    void seventeenKeywordsSplitIntoThreeQueries() {
        var queries = SearchQueryRules.effectiveQueries(words(17));

        assertThat(queries).hasSize(3);
        assertThat(queries).allSatisfy(q -> assertThat(keywords(q)).hasSizeLessThanOrEqualTo(8));
        assertThat(String.join(" ", queries)).isEqualTo(words(17));
    }

    @Test
    void thirtyKeywordsSplitIntoAtMostThreeQueriesWithoutDroppingWords() {
        var queries = SearchQueryRules.effectiveQueries(words(30));

        assertThat(queries).hasSize(3);
        assertThat(String.join(" ", queries)).isEqualTo(words(30));
    }

    @Test
    void mediaNamesAreSeparatedFromTopicKeywords() {
        var queries = SearchQueryRules.effectiveQueries(
                "36氪 量子位 机器之心 2025 2026 大模型 进展 多模态 Agent 具身智能 年度盘点");

        assertThat(queries).containsExactly("2025 2026 大模型 进展 多模态 Agent 具身智能 年度盘点");
    }

    @Test
    void mediaNamesAreStrippedBeforeSplitting() {
        var queries = SearchQueryRules.effectiveQueries("36氪 a b c d e f g h i j");

        assertThat(queries).hasSize(2);
        assertThat(queries).allSatisfy(q -> assertThat(q).doesNotContain("36氪"));
        assertThat(String.join(" ", queries)).isEqualTo("a b c d e f g h i j");
    }

    @Test
    void allMediaQueryFallsBackToOriginalKeywords() {
        assertThat(SearchQueryRules.effectiveQueries("36氪 量子位")).containsExactly("36氪 量子位");
    }

    @Test
    void mediaDetectionIsCaseInsensitive() {
        assertThat(SearchQueryRules.effectiveQueries("InfoQ 大模型")).containsExactly("大模型");
    }

    @Test
    void domesticMediaNamesAreRecognized() {
        assertThat(SearchQueryRules.effectiveQueries("科技日报 人工智能产业政策"))
                .containsExactly("人工智能产业政策");
    }

    @Test
    void siteOperatorIsKeptAsTopicKeyword() {
        assertThat(SearchQueryRules.effectiveQueries("大模型 进展 site:36kr.com"))
                .containsExactly("大模型 进展 site:36kr.com");
    }

    @Test
    void mediaNameWithTrailingPunctuationIsRecognized() {
        assertThat(SearchQueryRules.effectiveQueries("36氪， 量子位、 大模型 进展"))
                .containsExactly("大模型 进展");
    }

    @Test
    void blankQueryReturnsNoQueries() {
        assertThat(SearchQueryRules.effectiveQueries(null)).isEmpty();
        assertThat(SearchQueryRules.effectiveQueries("  \t ")).isEmpty();
    }

    @Test
    void splitQueriesAreIdempotent() {
        var queries = SearchQueryRules.effectiveQueries(words(17));

        assertThat(queries).allSatisfy(q ->
                assertThat(SearchQueryRules.effectiveQueries(q)).containsExactly(q));
    }

    private static String[] keywords(String query) {
        return query.split("\\s+");
    }

    private static String words(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> "w" + i)
                .collect(Collectors.joining(" "));
    }
}
