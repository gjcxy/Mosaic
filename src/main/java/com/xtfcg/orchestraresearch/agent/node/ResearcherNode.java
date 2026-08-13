package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.tool.RagTool;
import com.xtfcg.orchestraresearch.tool.SearchTool;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;

import java.util.List;
import java.util.Map;

/**
 * 研究员节点,负责数据采集（网络搜索 + RAG）
 * <p>
 * 职责：执行规划器派发的信息采集子任务。
 * 通过 ReAct 循环交替调用网络搜索（SearchTool/Tavily）与知识库检索（RagTool）工具采集数据，
 * 采集完成后用 done 动作输出完整结果（由规划器作为子任务中间结果消费）。
 */
@Slf4j
public class ResearcherNode extends ReActBaseAgent {

    @Resource
    private PromptManagement promptManagement;
    @Resource
    private SearchTool searchTool;
    @Resource
    private RagTool ragTool;

    public ResearcherNode(MessageSession messageSession) {
        // 研究员使用独立 schema：动作仅为 done + 采集工具（由 toolCallbackProvider 动态并入）
        super(messageSession, "schema/schemaResearcher.json");
    }

    @Override
    protected String getCurrentStatus() {
        return getPrompt(Constant.Prompts.BROWSER_STATUS_CONTEXT, Map.of(
                "stepData", StrUtil.format("{}/{}", super.currentStep, super.reActConfig.getMaxStep()),
                "dateTime", DateUtil.now()));
    }

    @Override
    protected void addInitInput(List<Message> inputList, String task) {
        // 系统消息：采集规则（思考-行动-观察循环、JSON 输出格式、工具使用策略）
        inputList.add(SystemMessage.builder()
                .text(this.promptManagement.getPrompt(Constant.Prompts.BROWSER_COLLECTOR_SYSTEM))
                .build());

        // 用户消息：研究主题 + 已知上下文（占位符替换）
        inputList.add(UserMessage.builder()
                .text(this.getPrompt(Constant.Prompts.BROWSER_COLLECTOR_USER_TASK, Map.of(
                        Constant.TASK, task,
                        "context", "")))
                .build());

        // 历史记忆起点标记
        inputList.add(UserMessage.builder()
                .text("[你的历史记忆从此处开始]")
                .build());
    }

    @Override
    protected List<ToolCallbackProvider> toolCallbackProvider() {
        // 将搜索与知识库检索工具并入 ReAct schema 与动作注册表
        return List.of(
                () -> ToolCallbacks.from(searchTool),
                () -> ToolCallbacks.from(ragTool));
    }

    private String getPrompt(String name, Map<String, Object> params) {
        String prompt = this.promptManagement.getPrompt(name);
        return StrUtil.format(prompt, params);
    }
}
