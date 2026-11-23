package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.tool.RagTool;
import com.xtfcg.orchestraresearch.tool.SearchCoverageGuard;
import com.xtfcg.orchestraresearch.tool.SearchTool;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 研究员节点,负责数据采集（网络搜索 + RAG）
 * <p>
 * 职责：执行规划器派发的信息采集子任务。
 * 通过 ReAct 循环交替调用网络搜索（SearchTool/Tavily）与知识库检索（RagTool）工具采集数据，
 * 采集完成后用 done 动作输出完整结果（由规划器作为子任务中间结果消费）。
 */
@Slf4j
public class ResearcherNode extends ReActBaseAgent {

    private static final int MAX_COVERED_IN_PROMPT = 20;

    @Resource
    private PromptManagement promptManagement;
    @Resource
    private SearchTool searchTool;
    @Resource
    private RagTool ragTool;
    // @Primary 实现（HybridRagSearchService）：向量 + 全文 RRF 融合
    @Resource
    private RagSearchService ragSearchService;
    // 每个 Researcher 实例独立维护覆盖集（Agent 为 prototype，不能放进单例 SearchTool）
    private SearchCoverageGuard searchCoverageGuard = new SearchCoverageGuard();

    public ResearcherNode(MessageSession messageSession) {
        // 研究员使用独立 schema：动作仅为 done + 采集工具（由 toolCallbackProvider 动态并入）
        super(messageSession, "schema/schemaResearcher.json");
    }

    @Override
    protected String getCurrentStatus() {
        var base = getPrompt(Constant.Prompts.BROWSER_STATUS_CONTEXT, Map.of(
                "stepData", StrUtil.format("{}/{}", super.currentStep, super.reActConfig.getMaxStep()),
                "dateTime", DateUtil.now()));
        var covered = searchCoverageGuard.coveredQueries();
        var sb = new StringBuilder(base);
        sb.append("\n# 已覆盖的网络搜索方向（覆盖度 ≥80% 的重复 query 会被系统拒绝）\n");
        if (covered.isEmpty()) {
            sb.append("（暂无）\n");
        } else {
            covered.stream().limit(MAX_COVERED_IN_PROMPT)
                    .forEach(query -> sb.append("- ").append(query).append('\n'));
            if (covered.size() > MAX_COVERED_IN_PROMPT) {
                sb.append("- …（另有 ")
                        .append(covered.size() - MAX_COVERED_IN_PROMPT)
                        .append(" 条省略）\n");
            }
        }
        return sb.toString();
    }

    @Override
    protected void addInitInput(List<Message> inputList, String task) {
        // 系统消息：采集规则（思考-行动-观察循环、JSON 输出格式、工具使用策略）
        inputList.add(SystemMessage.builder()
                .text(this.promptManagement.getPrompt(Constant.Prompts.BROWSER_COLLECTOR_SYSTEM))
                .build());

        // 用户消息：研究主题 + 知识库预检索上下文（占位符替换）
        inputList.add(UserMessage.builder()
                .text(this.getPrompt(Constant.Prompts.BROWSER_COLLECTOR_USER_TASK, Map.of(
                        Constant.TASK, task,
                        "context", this.prebuildKnowledgeContext(task))))
                .build());

        // 记忆栅栏起始标记（研究员不启用记忆，此处恒为空记忆区）
        inputList.add(UserMessage.builder()
                .text(MEMORY_FENCE_START)
                .build());
    }

    @Override
    protected List<ToolCallbackProvider> toolCallbackProvider() {
        // 将搜索与知识库检索工具并入 ReAct schema 与动作注册表
        return List.of(
                () -> ToolCallbacks.from(searchTool),
                () -> ToolCallbacks.from(ragTool));
    }

    @Override
    protected void initActionMap() {
        actionRegistry.clear();
        super.initActionMap();
        wrapSearchAction();
    }

    /**
     * 包装 searchWeb：重复方向直接返回拒绝提示，不调用真实搜索。
     */
    void wrapSearchAction() {
        var delegate = actionRegistry.get("searchWeb");
        if (delegate == null) {
            return;
        }
        actionRegistry.put("searchWeb", params -> {
            var query = params == null ? null : MapUtil.getStr(params, "query");
            Optional<SearchCoverageGuard.Rejection> rejection;
            try {
                rejection = searchCoverageGuard.check(query);
            } catch (Exception e) {
                log.warn("搜索覆盖度检查失败（放行本次搜索）: {}", e.getMessage());
                return delegate.apply(params);
            }
            if (rejection.isEmpty()) {
                return delegate.apply(params);
            }
            var hit = rejection.get();
            log.info("🚫 重复搜索已拦截 query={} matched={} similarity={}",
                    query, hit.matchedQuery(),
                    String.format(Locale.ROOT, "%.2f", hit.similarity()));
            return duplicateMessage(hit);
        });
    }

    private String duplicateMessage(SearchCoverageGuard.Rejection rejection) {
        var message = StrUtil.format(
                "重复搜索已跳过：「{}」与已执行「{}」覆盖度 {}（阈值 {}）。"
                        + "请更换数据口径、对象、时间范围或来源，不要换词重搜同一维度。",
                rejection.query(), rejection.matchedQuery(),
                String.format(Locale.ROOT, "%.2f", rejection.similarity()),
                String.format(Locale.ROOT, "%.2f", SearchCoverageGuard.DEFAULT_THRESHOLD));
        if (searchCoverageGuard.consecutiveRejections() >= 3) {
            message += "连续 3 次重复搜索被跳过；如果已无新的采集方向，请立即使用 done 汇总已有数据并说明缺口。";
        }
        return message;
    }

    /**
     * 知识库预检索兜底：Researcher 启动时先把研究主题送去知识库检索，命中内容注入
     * "已知上下文"占位符。不依赖模型在 ReAct 循环中自觉调用 searchKnowledgeBase
     * （免费模型常只选用网络搜索），保证内部沉淀内容一定进入采集视野；
     * 检索失败仅降级为空上下文，不阻断采集流程。
     */
    private String prebuildKnowledgeContext(String task) {
        try {
            var hits = ragSearchService.search(task, 3);
            if (hits.isEmpty()) {
                return "";
            }
            log.info("📚 知识库预检索命中 {} 条，注入已知上下文", hits.size());
            return hits.stream()
                    .map(h -> StrUtil.truncateUtf8(h, 800))
                    .reduce((a, b) -> a + "\n" + b)
                    .orElse("");
        } catch (Exception e) {
            log.warn("知识库预检索失败（降级为空上下文）: {}", e.getMessage());
            return "";
        }
    }

    private String getPrompt(String name, Map<String, Object> params) {
        String prompt = this.promptManagement.getPrompt(name);
        return StrUtil.format(prompt, params);
    }
}
