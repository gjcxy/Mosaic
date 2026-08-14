package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.Agent;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.agent.node.AnalystNode;
import com.xtfcg.orchestraresearch.agent.node.WriterNode;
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
 * 生成类节点（AnalystNode / WriterNode）测试：
 * 1. analystAgent / writerAgent 能经 AgentFactory 原型创建
 * 2. 新增提示词均被 PromptManagement 加载
 * 3. WriterNode 的 system/user 提示词装配正确、{task} 占位符被真实替换
 * 4. extractHtml 能剥离 ```html 围栏与前导解释文字
 */
@SpringBootTest(properties = "AGENT_API_KEY=dummy-key-for-test")
class GenerationNodeTest {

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

    private Agent newAgent(AgentTypeEnum type) {
        return AgentFactory.getAgent(type).apply(session);
    }

    @Test
    void generationAgentsCanBeCreated() {
        var analyst = newAgent(AgentTypeEnum.ANALYST_AGENT);
        assertNotNull(analyst);
        assertInstanceOf(AnalystNode.class, analyst);

        var writer = newAgent(AgentTypeEnum.WRITER_AGENT);
        assertNotNull(writer);
        assertInstanceOf(WriterNode.class, writer);
    }

    @Test
    void generationPromptsLoaded() {
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.DATA_ANALYST_SYSTEM));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.DATA_ANALYST_USER_TASK));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_SYSTEM));
        assertNotNull(promptManagement.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR_GENERATION));
    }

    @Test
    void writerPromptAssembly() throws Exception {
        WriterNode writer = (WriterNode) newAgent(AgentTypeEnum.WRITER_AGENT);

        Method system = GenerationBaseAgent.class.getDeclaredMethod("systemPrompt", String.class);
        system.setAccessible(true);
        String sys = (String) system.invoke(writer, "任务X");
        assertNotNull(sys);
        assertFalse(sys.isEmpty());

        Method user = GenerationBaseAgent.class.getDeclaredMethod("userPrompt", String.class);
        user.setAccessible(true);
        String usr = (String) user.invoke(writer, "任务X");
        assertNotNull(usr);
        assertTrue(usr.contains("任务X"), "user 提示词应包含任务内容");
        assertFalse(usr.contains("{task}"), "user 提示词占位符应被替换");
    }

    @Test
    void extractHtmlStripsFencesAndPreamble() throws Exception {
        Method extract = WriterNode.class.getDeclaredMethod("extractHtml", String.class);
        extract.setAccessible(true);

        // ```html 围栏被剥离
        assertEquals("<html><body>报告</body></html>",
                extract.invoke(null, "下面是我生成的报告：\n```html\n<html><body>报告</body></html>\n```\n希望有帮助"));

        // 前导解释文字被截断，保留 DOCTYPE 起的完整文档
        assertEquals("<!DOCTYPE html>\n<html></html>",
                extract.invoke(null, "这是解释文字\n<!DOCTYPE html>\n<html></html>"));

        // 纯 HTML 原样返回
        assertEquals("<html>frag</html>",
                extract.invoke(null, "<html>frag</html>"));
    }

    @Test
    void writerResultContainsFileIdAndUrl() throws Exception {
        Method format = WriterNode.class.getDeclaredMethod("formatReportResult", String.class, String.class);
        format.setAccessible(true);

        var result = (String) format.invoke(null, "abc123", "http://localhost:8090/content/open/abc123");
        assertTrue(result.contains("报告文件ID:abc123"), "返回结果应包含文件ID，供 ReviewerNode 读回报告");
        assertTrue(result.contains("http://localhost:8090/content/open/abc123"), "返回结果应包含预览链接");
    }
}
