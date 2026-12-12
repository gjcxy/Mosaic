# Reviewer-Judge 流式化 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将 Reviewer 结构化判定改为静默流式聚合，绕开供应商对非流式请求的 180s 硬切，保留 kimi 判定质量与现有截断/取消语义。

**Architecture:** 只改 `ReviewerNode.reviewByLLM` 的终止调用：改为 `planChatClient.stream()` + `CancellableStreamCollector.consume` 静默拼接 content delta；新增同包静态聚合器与单测；机器评估、提示词、网关路由均不变。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · JUnit 5 · AssertJ · Mockito · Maven

**Design:** `docs/superpowers/specs/2026-11-29-reviewer-judge-streaming-design.md`

## Global Constraints

- Java 17：禁止使用 `List.getLast()` 等 Java 21 API。
- 只跑受影响模块的定向测试；最后执行一次合并回归命令，不要跑全量 `mvn test`。
- 不新增依赖；不修改 `application.yaml`。
- 保持现有语义：Reviewer 判定 `finish_reason=length` 仍抛 `LlmOutputTruncatedException`；取消不推 error；流式 chunk 不推给客户端。
- 不 stage `src/main/resources/application.yaml` 的既有本地修改，也不 stage `benchmark/` 未跟踪产物。
- commit message 用中文短句；本次代码、测试、README 合并为一次提交。

## 开工前基线

- [ ] **Step 0: 确认受影响测试当前为绿**

```bash
mvn -Dtest=ReviewerNodeModelTest,ReviewerNodeInputTest,ReviewerNodeCompletenessTest,ReviewerNodeMaxTokensTest,GenerationBaseAgentTruncationTest test
```

Expected: `BUILD SUCCESS`。若基线不绿，先停下排查，不要开始改动。

---

## File Structure

**Modify**
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNode.java` — 结构化判定改流式聚合；新增 `collectReviewStream` 与 `ReviewStream`。
- `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeModelTest.java` — 机器评估 mock `call`、判定 mock `stream`。
- `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeInputTest.java` — 同上。
- `README.md` — 更新取消边界、审核返修闭环、新增 180s 硬切约束。

**Create**
- `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeStreamTest.java` — 聚合器单测。

---

### Task 1: Reviewer 结构化判定改静默流式聚合

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNode.java`
- Create: `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeStreamTest.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeModelTest.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeInputTest.java`
- Modify: `README.md`

**Interfaces:**
- Consumes: `GenerationBaseAgent.isFinishReasonLength(ChatResponse)`（protected static）、`GenerationBaseAgent.onTruncated(String)`、`CancellableStreamCollector.consume(Flux<T>, Consumer<T>, BooleanSupplier)`、`MessageSession.isCancelled()`。
- Produces: `ReviewerNode.collectReviewStream(Flux<ChatResponse>, BooleanSupplier)` 返回 `ReviewerNode.ReviewStream`；`ReviewStream.content()` 为拼接后的 JSON 文本，`ReviewStream.truncated()` 表示是否 `finish_reason=length`。

- [ ] **Step 1: 写失败测试（新建聚合器单测）**

创建 `src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeStreamTest.java`：

```java
package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Reviewer 结构化判定改为静默流式聚合：
 * content delta 要完整拼接，finish_reason=length 要识别，取消/错误不能吞。
 */
class ReviewerNodeStreamTest {

    @Test
    void concatenatesContentDeltas() {
        var result = ReviewerNode.collectReviewStream(Flux.just(
                response("{\"quality_check\":", null),
                response(null, null),
                response("{\"passed\":true}}", "stop")), () -> false);

        assertThat(result.content()).isEqualTo("{\"quality_check\":{\"passed\":true}}");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void detectsLengthFinishReason() {
        var result = ReviewerNode.collectReviewStream(Flux.just(
                response("{\"quality_check\":", "stop"),
                response("{\"passed\":false", "length")), () -> false);

        assertThat(result.content()).isEqualTo("{\"quality_check\":{\"passed\":false");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void cancelledBeforeSubscribeThrows() {
        assertThatThrownBy(() -> ReviewerNode.collectReviewStream(
                Flux.just(response("never", "stop")), () -> true))
                .isInstanceOf(TaskCancelledException.class);
    }

    @Test
    void streamErrorPropagates() {
        assertThatThrownBy(() -> ReviewerNode.collectReviewStream(
                Flux.<ChatResponse>error(new IllegalStateException("boom")), () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("boom");
    }

    private static ChatResponse response(String text, String finishReason) {
        var message = new AssistantMessage(text == null ? "" : text);
        var generation = finishReason == null
                ? new Generation(message)
                : new Generation(message,
                        ChatGenerationMetadata.builder().finishReason(finishReason).build());
        return ChatResponse.builder().generations(List.of(generation)).build();
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=ReviewerNodeStreamTest test
```

Expected: `COMPILATION ERROR` — `cannot find symbol: method collectReviewStream(Flux<ChatResponse>,BooleanSupplier)`。

- [ ] **Step 3: 实现流式聚合**

修改 `ReviewerNode.java` 的 import 区，新增：

```java
import com.xtfcg.orchestraresearch.agent.CancellableStreamCollector;
import org.springframework.ai.chat.model.ChatResponse;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
```

把 `reviewByLLM` 方法体替换为：

```java
    private String reviewByLLM(String task, String reportText, String machineScores) {
        var system = this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER);
        var user = StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK),
                Map.of(
                        Constant.TASK, task,
                        "reportContent", reportText,
                        "machineScores", machineScores));
        // 非流式请求会被供应商在约 180s 硬切（kimi 长推理必超），改为静默流式聚合：
        // 只累计 content delta，不向客户端推送 chunk；截断/取消语义与生成类 Agent 一致。
        var result = collectReviewStream(
                this.planChatClient.prompt()
                        .system(system)
                        .user(user)
                        // 显式设输出上限：判定 JSON 随报告长度与问题数增长，不设会落到服务端默认 4096，
                        // 截断后 Planner 读不到 quality_check.passed，审核-返修闭环失灵
                        .options(DeepSeekChatOptions.builder().maxTokens(this.maxTokens()).build())
                        .stream()
                        .chatResponse(),
                () -> this.messageSession != null && this.messageSession.isCancelled());
        // 判定 JSON 被 max_tokens 截断：不能把残缺结果返回给 Planner
        if (result.truncated()) {
            return this.onTruncated(result.content());
        }
        return result.content();
    }

    /**
     * 静默收集结构化审核的流式响应：只拼接 content delta，不向客户端推送。
     * 供应商对非流式请求约 180s 硬切，流式按块到达可绕开；取消由收集器轮询处理。
     */
    static ReviewStream collectReviewStream(Flux<ChatResponse> flux, BooleanSupplier cancelled) {
        var content = new StringBuilder();
        var truncated = new AtomicBoolean(false);
        CancellableStreamCollector.consume(flux, chunk -> {
            if (isFinishReasonLength(chunk)) {
                truncated.set(true);
            }
            var generation = chunk == null ? null : chunk.getResult();
            if (generation != null && generation.getOutput() != null) {
                content.append(StrUtil.nullToEmpty(generation.getOutput().getText()));
            }
        }, cancelled);
        return new ReviewStream(content.toString(), truncated.get());
    }

    /**
     * 流式审核聚合结果：content 为判定 JSON 全文，truncated 表示 finish_reason=length。
     */
    record ReviewStream(String content, boolean truncated) {
    }
```

同时更新类注释第 2 条，改为：

```java
 * 2. LLM 结构化审核（静默流式聚合，绕开非流式 180s 硬切）：
 *    基于 QualityReviewerPrompt 协议输出维度分、是否通过与修改建议，机器分作为参考注入。
```

- [ ] **Step 4: 跑新测试确认通过**

```bash
mvn -Dtest=ReviewerNodeStreamTest test
```

Expected: `BUILD SUCCESS`，4 个用例通过。

- [ ] **Step 5: 更新两个既有测试为 stream mock**

`ReviewerNodeModelTest.java` 的完整内容替换为：

```java
package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ReviewerNode 模型分工单元测试（纯单元测试，不启动 Spring 上下文）：
 * 审核的两步（机器评估 judge + 结构化判定）都必须走计划模型（plan-model，强模型），
 * 执行模型（agent-model）不参与审核。
 * <p>
 * 判定的 passed 直接决定是否触发返修——一轮返修 = 一整轮 Writer + Reviewer 的 token 成本，
 * 用弱模型做判定不划算（旧实现：judge 走 plan 模型、判定却走 agent 模型）。
 */
class ReviewerNodeModelTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String JUDGE_JSON =
            "{\"relevancy\":0.9,\"correctness\":0.8,\"faithfulness\":0.85,\"feedback\":\"结构完整\"}";
    private static final String REVIEW_JSON =
            "{\"quality_check\":{\"passed\":true,\"overall_score\":88,\"summary\":\"达到交付标准\"}}";

    /** 捕获型会话：收集所有发送的 DTO */
    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
            sent.add(messageDTO);
        }
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }

    @Test
    void bothReviewStepsUsePlanModel() {
        var planModel = mock(ChatModel.class);
        var agentModel = mock(ChatModel.class);
        // 第 1 次调用 = 机器评估 judge（阻塞），第 2 次 = 结构化判定（流式）
        when(planModel.call(any(Prompt.class))).thenReturn(response(JUDGE_JSON));
        when(planModel.stream(any(Prompt.class))).thenReturn(Flux.just(response(REVIEW_JSON, "stop")));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn("<html><body>报告正文</body></html>".getBytes(StandardCharsets.UTF_8));

        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var session = new CapturingSession();
        var reviewer = new ReviewerNode(session);
        // 两个客户端都按项目测试惯例注入（与 GenerationBaseAgentStreamTest 同款）
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "chatClient", ChatClient.builder(agentModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", promptManagement);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        var result = reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        // 机器评估走阻塞 call，结构化判定走流式 stream；两步都必须显式设输出上限
        var callCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).call(callCaptor.capture());
        var streamCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).stream(streamCaptor.capture());
        for (Prompt prompt : List.of(callCaptor.getValue(), streamCaptor.getValue())) {
            assertThat(prompt.getOptions()).isInstanceOf(DeepSeekChatOptions.class);
            assertThat(((DeepSeekChatOptions) prompt.getOptions()).getMaxTokens()).isEqualTo(16384);
        }
        // 执行模型完全不参与审核
        verify(agentModel, never()).call(any(Prompt.class));
        verify(agentModel, never()).stream(any(Prompt.class));
        // 返回的是判定结果本身（不是 judge 的机器分）
        assertThat(result).isEqualTo(REVIEW_JSON);
    }

    @Test
    void truncatedReviewJsonFailsInsteadOfReturningPassed() {
        var planModel = mock(ChatModel.class);
        // 结构化判定被 max_tokens 截断：不能把残缺 JSON 返回给 Planner
        when(planModel.call(any(Prompt.class))).thenReturn(response(JUDGE_JSON));
        when(planModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(response(REVIEW_JSON, "length")));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn("<html><body>报告正文</body></html>".getBytes(StandardCharsets.UTF_8));

        var promptManagement = mock(PromptManagement.class);
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", promptManagement);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        var result = reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        assertThat(reviewer.isFailed()).isTrue();
        assertThat(result).contains("max_tokens").contains("截断");
    }
}
```

`ReviewerNodeInputTest.java` 的完整内容替换为：

```java
package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审核输入不应把 CSS/JS 当正文：结构化提取后只保留标题、段落、列表、表格。
 */
class ReviewerNodeInputTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String JUDGE_JSON =
            "{\"relevancy\":0.9,\"correctness\":0.8,\"faithfulness\":0.85,\"feedback\":\"ok\"}";
    private static final String REVIEW_JSON =
            "{\"quality_check\":{\"passed\":true,\"overall_score\":88,\"summary\":\"ok\"}}";
    private static final String HTML = """
            <html><head><style>:root { --bg: #f4f7fb; color: red; }</style></head>
            <body><h1>研究报告</h1><p>正文内容</p></body></html>
            """;

    static class CapturingSession implements MessageSession {
        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
        }
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text))))
                .build();
    }

    @Test
    void reviewInputDropsCssAndKeepsHeadingStructure() {
        var planModel = mock(ChatModel.class);
        // 第 1 次调用 = 机器评估 judge（阻塞），第 2 次 = 结构化判定（流式）
        when(planModel.call(any(Prompt.class))).thenReturn(response(JUDGE_JSON));
        when(planModel.stream(any(Prompt.class))).thenReturn(Flux.just(response(REVIEW_JSON)));

        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID)).thenReturn(HTML.getBytes(StandardCharsets.UTF_8));

        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.MACHINE_EVALUATION)).thenReturn("judge-system");
        when(prompts.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK))
                .thenReturn("judge-user {task} {reportContent}");
        when(prompts.getPrompt(Constant.Prompts.QUALITY_REVIEWER)).thenReturn("review-system");
        when(prompts.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK))
                .thenReturn("review-user {task} {reportContent} {machineScores}");

        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "planChatClient", ChatClient.builder(planModel).build());
        ReflectionTestUtils.setField(reviewer, "promptManagement", prompts);
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);

        reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        var callCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).call(callCaptor.capture());
        var streamCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(planModel, times(1)).stream(streamCaptor.capture());
        for (Prompt prompt : List.of(callCaptor.getValue(), streamCaptor.getValue())) {
            assertThat(prompt.getContents()).doesNotContain("--bg", "color: red")
                    .contains("# 研究报告", "正文内容");
        }
    }
}
```

- [ ] **Step 6: 跑受影响的合并回归**

```bash
mvn -Dtest=ReviewerNodeStreamTest,ReviewerNodeModelTest,ReviewerNodeInputTest,ReviewerNodeCompletenessTest,ReviewerNodeMaxTokensTest,GenerationBaseAgentTruncationTest test
```

Expected: `BUILD SUCCESS`，全部通过；`ReviewerNodeCompletenessTest` 仍验证完整性检查失败时不调用 LLM。

- [ ] **Step 7: 更新 README**

把「审核返修闭环」一条改为：

```markdown
- **审核返修闭环**：ReviewerNode 对成稿评审（机器评估 + 结构化判定，均走 plan-model；结构化判定静默流式聚合，绕开非流式 180s 硬切），不通过时携带意见回到 Planner 进入返修轮次，直至通过或达到轮次上限。
```

把「主动停止」的取消边界一条改为：

```markdown
- 取消边界：流式路径（默认全链路 `stream: true`）毫秒级中断；机器评估等非流式调用不可中断，取消在其返回后生效（有界延迟）。Reviewer 结构化判定已改静默流式聚合，可毫秒级中断。
```

在「已知约束」的 `- **Reviewer 输入**` 一条之后新增：

```markdown
- **非流式 180s 硬切**：供应商对非流式请求约 180s 强制断开（应用层 `timeoutMs` 只约束流式块间空闲）。Reviewer 结构化判定走静默流式聚合（不向客户端推 chunk），kimi 长推理不再被切断；机器评估仍为非流式，实测 45s 内完成。
```

- [ ] **Step 8: Commit**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNode.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeStreamTest.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeModelTest.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNodeInputTest.java \
        README.md
git commit -m "fix(reviewer): 结构化判定改流式聚合"
```

不 stage `src/main/resources/application.yaml`、`benchmark/`、`docs/superpowers/specs/2026-11-29-reviewer-judge-streaming-design.md` 与计划文件本身。

---

### Task 2: 真实任务验收（人工，执行前与用户确认）

**Files:** 无代码改动；产物写到 `benchmark/verify_reviewer16k/`（未跟踪，不提交）。

**说明：** 该步骤会消耗真实 LLM 调用并运行 20~40 分钟，仅在用户确认、内存充足且 8090 无旧进程时执行。

- [ ] **Step 1: 启动应用**

```bash
mvn spring-boot:run > benchmark/verify_reviewer16k/app_streaming.log 2>&1
```

Expected: 启动后 `curl -s http://localhost:8090/actuator/health` 有响应（ES 可能 DOWN，为已知兼容问题）。

- [ ] **Step 2: 发送与历史一致的真实任务**

```bash
python ws_research_capture.py "分析2026年AI对传统程序员岗位的冲击，我想知道为什么网上的人都说计算机寒冬到了，制作出报告。" 2700 benchmark/verify_reviewer16k/capture_streaming.jsonl
```

Expected: 最终收到 `{"type":"end","text":"任务流程结束"}`，脚本输出 `DONE=True`（任务质量本身可能通过或不通过，本步骤只验证 Judge 调用形态）。

- [ ] **Step 3: 检查 Langfuse 中的 Judge 调用**

从 capture 日志取 conversationId 并生成分析：

```bash
SESSION=$(grep "SENT" benchmark/verify_reviewer16k/capture_streaming.log \
    | sed -E 's/.*SENT ([^ ]+) .*/\1/' | head -1)
echo "session=$SESSION"
python benchmark/analyze_langfuse_run.py --session "$SESSION" \
    --report-dir D:/tmp/my-manus \
    --out benchmark/verify_reviewer16k/trace_analysis_streaming.md
```

Expected:
- `Reviewer-Judge` 仅 1 条 kimi-k3.1-pro 调用，`finish=STOP`，`max_tokens=16384`；
- 不再出现 3 条 180s 空转的 `Reviewer-Judge | kimi | (空 finish) | 0 | 0`；
- 「命中截断信号」为「无」；
- 应用日志中该 Judge callId 无 `kind=TIMEOUT` 重试记录。

- [ ] **Step 4: （可选）取消冒烟**

在 Judge 运行期间执行：

```bash
python ws_cancel_smoke.py "分析2026年AI对传统程序员岗位的冲击，我想知道为什么网上的人都说计算机寒冬到了，制作出报告。"
```

Expected: 收到「已收到停止请求」「任务已取消」与 `end`；WebSocket 断开后底层流在约 100ms 内结束。

---

## 验收标准

- 聚合器单测 4 个全绿：拼接、length、取消早退、错误传播。
- `ReviewerNodeModelTest` 验证机器评估 `call` + 判定 `stream` 均走 plan-model 且 `maxTokens=16384`。
- `ReviewerNodeInputTest` 验证流式判定输入同样剥离 CSS。
- 真实任务中 Reviewer-Judge 不再连续 3×180s 空等；kimi 流式完成、无 LENGTH。
- README 三条说明与实现一致。

## 风险与回滚

- 流中途失败无降级：首块后错误直接导致本次审核失败（任务按失败收尾）；如发生频率高，再按 spec 第 6 节加「流失败 → deepseek 再判一次」。
- 回滚：恢复 `reviewByLLM` 的 `.call().chatResponse()` 原实现，并还原两个测试的 mock 与 README 三条说明。
