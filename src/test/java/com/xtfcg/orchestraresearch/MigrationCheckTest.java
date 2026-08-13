package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.Agent;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 迁移验证测试：
 * 1. planningAgent 能被成功创建 —— 验证 ReActBaseAgent 的 ChatClient 注入修复生效
 *    （修复前 @Resource(name = "mainAgentModel") 指向 ChatModel 类型不符，创建时抛异常）
 * 2. PromptManagement 能加载到 prompts 目录下的所有提示词文件
 */
@SpringBootTest(properties = "AGENT_API_KEY=dummy-key-for-test")
class MigrationCheckTest {

    @Resource
    private ApplicationContext applicationContext;

    @Test
    void plannerAgentCanBeCreated() {
        MessageSession session = new MessageSession() {
            @Override
            public void receiveMessages(DialogMessageDTO messageDTO) {
            }

            @Override
            public String readMessage() {
                return "";
            }

            @Override
            public void sendMessage(String msg) {
            }

            @Override
            public void sendMessage(DialogMessageDTO messageDTO) {
            }
        };

        // 与 WebSocketServiceImpl 相同的创建路径
        Agent agent = AgentFactory.getAgent(AgentTypeEnum.PLANNING_AGENT).apply(session);
        assertNotNull(agent, "planningAgent 应能创建（ReActBaseAgent 的 ChatClient 注入必须成功）");
    }

    @Test
    void promptsAreLoaded() {
        PromptManagement pm = applicationContext.getBean(PromptManagement.class);
        assertNotNull(pm.getPrompt(Constant.Prompts.RESEARCH_PLANNER_USER_TASK), "ResearchPlannerUserTask 应被加载");
        assertNotNull(pm.getPrompt(Constant.Prompts.RESEARCH_PLANNER_SYSTEM), "ResearchPlannerSystem 应被加载");
        assertNotNull(pm.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR), "SubTaskExecutor 应被加载");
        assertNotNull(pm.getPrompt(Constant.Prompts.BROWSER_COLLECTOR_SYSTEM), "BrowserCollectorSystem 应被加载");
    }
}
