package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ReActConfig;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.tool.SearchCoverageGuard;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResearcherCoverageGuardTest {

    @Test
    void duplicateSearchActionIsSkipped() {
        var agent = new ResearcherNode(mock(MessageSession.class));
        var calls = new ArrayList<String>();
        var registry = installFakeSearch(agent, calls);

        assertThat(registry.get("searchWeb").apply(Map.of("query", "AI 芯片 供给")))
                .isEqualTo("RESULTS");
        var rejected = registry.get("searchWeb").apply(Map.of("query", "AI 芯片 供给"));

        assertThat(rejected).contains("重复搜索已跳过");
        assertThat(calls).containsExactly("AI 芯片 供给");
    }

    @Test
    void differentQueryReachesSearchTool() {
        var agent = new ResearcherNode(mock(MessageSession.class));
        var calls = new ArrayList<String>();
        var registry = installFakeSearch(agent, calls);

        registry.get("searchWeb").apply(Map.of("query", "AI 芯片 供给"));
        registry.get("searchWeb").apply(Map.of("query", "AI 教育 落地 案例"));

        assertThat(calls).containsExactly("AI 芯片 供给", "AI 教育 落地 案例");
    }

    @Test
    void statusListsCoveredDirections() {
        var agent = new ResearcherNode(mock(MessageSession.class));
        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt("BrowserStatusContext"))
                .thenReturn("step={stepData} time={dateTime}");
        ReflectionTestUtils.setField(agent, "promptManagement", promptManagement);
        ReflectionTestUtils.setField(agent, "reActConfig", new ReActConfig());
        var registry = installFakeSearch(agent, new ArrayList<>());
        registry.get("searchWeb").apply(Map.of("query", "AI 芯片 供给"));

        var status = agent.getCurrentStatus();

        assertThat(status).contains("已覆盖的网络搜索方向").contains("AI 芯片 供给");
    }

    @Test
    void guardFailureDoesNotBlockSearch() {
        var agent = new ResearcherNode(mock(MessageSession.class));
        var guard = mock(SearchCoverageGuard.class);
        when(guard.check(any())).thenThrow(new IllegalStateException("boom"));
        ReflectionTestUtils.setField(agent, "searchCoverageGuard", guard);
        var calls = new ArrayList<String>();
        var registry = installFakeSearch(agent, calls);

        var result = registry.get("searchWeb").apply(Map.of("query", "AI 芯片 供给"));

        assertThat(result).isEqualTo("RESULTS");
        assertThat(calls).containsExactly("AI 芯片 供给");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Function<Map<String, Object>, String>> installFakeSearch(
            ResearcherNode agent, List<String> calls) {
        var registry = (Map<String, Function<Map<String, Object>, String>>)
                ReflectionTestUtils.getField(agent, "actionRegistry");
        registry.put("searchWeb", params -> {
            calls.add((String) params.get("query"));
            return "RESULTS";
        });
        ReflectionTestUtils.invokeMethod(agent, "wrapSearchAction");
        return registry;
    }
}
