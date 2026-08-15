package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.Agent;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.node.ReviewerNode;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ReviewerNode 测试：
 * 1. reviewerAgent 能经 AgentFactory 原型创建（评估器依赖的 planModel 注入正常）
 * 2. 审核提示词（系统协议 + 用户模板）被 PromptManagement 加载
 * 3. extractUuid 能从作家节点的结构化返回结果中提取报告文件ID
 */
@SpringBootTest(properties = "AGENT_API_KEY=dummy-key-for-test")
class ReviewerNodeTest {

    @Resource
    private PromptManagement promptManagement;

    private final MessageSession session = new MessageSession() {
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

    @Test
    void reviewerAgentCanBeCreated() {
        Agent reviewer = AgentFactory.getAgent(AgentTypeEnum.REVIEWER_AGENT).apply(session);
        assertNotNull(reviewer);
        assertInstanceOf(ReviewerNode.class, reviewer);
    }

    @Test
    void reviewerPromptsLoaded() {
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK));
    }

    @Test
    void extractUuidFromWriterResult() throws Exception {
        Method extract = ReviewerNode.class.getDeclaredMethod("extractUuid", String.class);
        extract.setAccessible(true);

        var uuid = "0123456789abcdef0123456789abcdef";
        var writerResult = "报告文件ID:" + uuid + "\n预览链接:http://localhost:8090/content/open/" + uuid;
        assertEquals(uuid, extract.invoke(null, writerResult));

        // 带解释文字（合并模板后的子任务上下文）也能提取
        var merged = "# 上下文\n报告文件ID:" + uuid + "\n# 最终任务\n生成报告\n# 子任务\n审核报告";
        assertEquals(uuid, extract.invoke(null, merged));

        // 未包含文件ID时返回 null
        assertNull(extract.invoke(null, "这是一个没有文件ID的任务"));
        assertNull(extract.invoke(null, (String) null));
    }
}
