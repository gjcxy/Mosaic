package com.xtfcg.orchestraresearch.agent;

import org.springframework.ai.chat.client.ChatClient;

public interface Agent {

    /**
     * 处理任务
     * @param task 任务描述
     * @return 处理结果
     */
    String solveTask(String task);

    /**
     * 获取当前 Agent 使用的模型客户端。
     * <p>
     * 供 ReAct 循环在每步调用 LLM 时按需获取（虚拟方法），
     * 子类可覆盖以使用不同的模型（如规划器绑定计划模型、执行器绑定主模型）。
     *
     * @return ChatClient 实例
     */
    ChatClient chatClient();

    /**
     * 获取 agent 名称
     * @return agent名称
     */
    default String name() {
        return this.getClass().getSimpleName();
    }
}
