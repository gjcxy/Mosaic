package com.xtfcg.orchestraresearch.agent;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.llm.gateway.LlmErrorKind;
import com.xtfcg.orchestraresearch.llm.gateway.LlmGateway;
import com.xtfcg.orchestraresearch.llm.gateway.LlmStreamRetryListener;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Flux;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单轮生成型智能体基类
 * <p>
 * 适用于无工具调用的纯生成任务（分析、撰写、审核）：一次 LLM 调用
 * （系统提示词 + 用户任务）直接输出结果，不需要 ReAct 循环。
 * 子类覆盖 {@link #systemPrompt(String)} / {@link #userPrompt(String)} 定制提示词，
 * {@link #maxTokens()} 定制单次输出上限。
 * <p>
 * 支持两种输出模式（由 agent-model.stream 控制）：流式时逐 chunk 推送增量文本
 * （type=stream，客户端按 streamId 拼接），非流式保持一次性返回。
 */
@Slf4j
public abstract class GenerationBaseAgent extends BaseAgent {

    // 注入 AiConfig 中定义的 chatClient（绑定 mainAgentModel）
    @Resource(name = "chatClient")
    protected ChatClient chatClient;
    @Resource
    protected PromptManagement promptManagement;
    // 注入模型配置（stream 开关与 maxTokens 语义）
    @Resource(name = ModelConfig.MAIN_AGENT_MODEL_CONFIG)
    protected ModelConfig.BaseModelConfig modelConfig;
    // 会话通道（流式推送增量文本；子类构造器传入）
    protected final MessageSession messageSession;
    // 当前流式批次标识：同一次生成的 stream 消息共享；对应 result 消息复用作为流终止标记
    protected String streamId;
    // 流式文本按该字符数批量推送（默认 200 字一条，兼顾打字机观感与消息量）
    @Value("${xtfcg.ai.stream.flush-chars:200}")
    private int streamFlushChars;

    protected GenerationBaseAgent(MessageSession messageSession) {
        this.messageSession = messageSession;
    }

    @Override
    protected String solve(String task) {
        return this.solveWithPrompts(this.systemPrompt(task), this.userPrompt(task),
                this.modelConfig.isStream(), null);
    }

    /**
     * 用指定提示词执行一次生成；分章节 Writer 可多次调用并共享 streamId。
     *
     * @param stream   是否流式（大纲等内部调用可强制阻塞，避免把中间 JSON 推给客户端）
     * @param streamId 流式批次标识；为空时自动生成
     */
    protected String solveWithPrompts(String systemPrompt, String userPrompt,
                                      boolean stream, String streamId) {
        log.info("[{}] 开始执行单轮生成任务", name());
        if (stream) {
            return this.solveStreaming(systemPrompt, userPrompt, streamId);
        }
        // 重试/限流由 LLM 网关统一处理，调用点不再自行包装
        var response = chatClient.prompt()
                .system(systemPrompt)
                .user(userPrompt)
                // 显式设置输出上限：不设置时落到服务端默认值（GLM 默认 4096），
                // 长输出（如整篇 HTML 报告）会被隐性截断
                .options(DeepSeekChatOptions.builder()
                        .maxTokens(this.maxTokens())
                        .build())
                .call()
                .chatResponse();
        var content = response.getResult().getOutput().getText();
        this.logUsage("blocking", response.getMetadata() == null ? null : response.getMetadata().getUsage());
        // finish_reason=length：输出被 max_tokens 砍断，禁止当成完整结果返回
        if (isFinishReasonLength(response)) {
            return this.onTruncated(content);
        }
        // 取消恰在非流式调用期间抵达：结果不再交付（软停止边界——调用不可中断，但结果不落盘/不下发）
        if (this.sessionCancelled()) {
            throw new TaskCancelledException();
        }
        return content;
    }

    /**
     * 流式生成：逐 chunk 推送增量文本（type=stream，按 {@code streamFlushChars} 节流），
     * 生成结束返回累加全文（下游契约与非流式一致：Writer 落盘 / Analyst 返回文本 / Reviewer 返回 JSON）。
     * <p>
     * 首块前重试由网关负责：本类通过 Reactor Context 注册 {@link LlmStreamRetryListener}，
     * 收到回调时清空累积文本并推送"生成中断"状态；首块后错误不重试，客户端需按 streamId 覆盖已收缓冲。
     * 最终错误推送 type=error 后原样抛出（由 BaseAgent.solveTask 兜底）。
     */
    private String solveStreaming(String systemPrompt, String userPrompt, String streamId) {
        this.streamId = StrUtil.isBlank(streamId)
                ? this.name() + "-" + UUID.randomUUID().toString().replace("-", "")
                : streamId;
        var full = new StringBuilder();
        var pending = new StringBuilder();
        // 流式响应的 finishReason 通常只出现在最后一个 chunk；保留最后一个非空值
        var finishReason = new AtomicReference<String>();
        // token usage 同样通常只出现在最后一个 chunk
        var usage = new AtomicReference<Usage>();
        var retryListener = new LlmStreamRetryListener() {
            @Override
            public void onRetry(int attempt, int maxAttempts, LlmErrorKind kind, long backoffMs) {
                // 网关只在首块前重试，此时通常尚未推送文本；重置累加器是防御性兜底
                full.setLength(0);
                pending.setLength(0);
                pushStatus(StrUtil.format("({} 生成中断，正在重试…)", name()));
            }
        };
        try {
            Flux<ChatResponse> flux = this.chatClient.prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .options(DeepSeekChatOptions.builder()
                            .maxTokens(this.maxTokens())
                            .build())
                    .stream()
                    .chatResponse()
                    .contextWrite(ctx -> ctx.put(LlmGateway.RETRY_LISTENER_KEY, retryListener));
            // 可取消订阅：chunk 到达即累加/节流推送；取消请求到达时中断订阅并抛 TaskCancelledException，
            // 由 solveTask → 顶层按"任务已取消"收尾（不推 error、不落盘）
            CancellableStreamCollector.consume(flux, resp -> {
                var generation = resp.getResult();
                if (generation != null && generation.getMetadata() != null
                        && StrUtil.isNotBlank(generation.getMetadata().getFinishReason())) {
                    finishReason.set(generation.getMetadata().getFinishReason());
                }
                if (resp.getMetadata() != null && resp.getMetadata().getUsage() != null) {
                    usage.set(resp.getMetadata().getUsage());
                }
                var output = generation == null ? null : generation.getOutput();
                if (output == null) {
                    return;
                }
                var delta = output.getText();
                if (StrUtil.isBlank(delta)) {
                    return;
                }
                full.append(delta);
                pending.append(delta);
                if (pending.length() >= this.streamFlushChars) {
                    this.pushStream(pending.toString());
                    pending.setLength(0);
                }
            }, this::sessionCancelled);
            if (pending.length() > 0) {
                this.pushStream(pending.toString());
            }
            this.logUsage("streaming", usage.get());
            // finish_reason=length：流虽然正常结束，但内容已被 max_tokens 砍断
            if ("length".equalsIgnoreCase(finishReason.get())) {
                return this.onTruncated(full.toString());
            }
            return full.toString();
        } catch (TaskCancelledException e) {
            // 取消信号：客户端已通过 status 得知取消，不推 error，原样上抛
            throw e;
        } catch (RuntimeException e) {
            this.pushError(e.getMessage());
            throw e;
        }
    }

    /**
     * 会话是否收到取消请求（协作式取消轮询点）。会话为 null（如单元测试替身）时视为未取消。
     */
    private boolean sessionCancelled() {
        return this.messageSession != null && this.messageSession.isCancelled();
    }

    /**
     * 推送流式增量文本（type=stream）
     */
    protected void pushStream(String delta) {
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_STREAM)
                .agent(this.name())
                .streamId(this.streamId)
                .text(delta)
                .build());
    }

    /**
     * 推送流程状态（type=status：进度、重试提示等）
     */
    protected void pushStatus(String text) {
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_STATUS)
                .agent(this.name())
                .text(text)
                .build());
    }

    /**
     * 推送错误信息（type=error）
     */
    protected void pushError(String message) {
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_ERROR)
                .agent(this.name())
                .text(message)
                .build());
    }

    /**
     * 记录单次生成的 token 用量；usage 缺失（部分网关/流式末块）时跳过。
     */
    private void logUsage(String mode, Usage usage) {
        if (usage == null) {
            return;
        }
        log.info("[{}] token usage {}: input={}, output={}, total={}",
                name(), mode, usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
    }

    /**
     * 判断响应是否被 max_tokens 截断（finish_reason=length）。
     */
    protected static boolean isFinishReasonLength(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getMetadata() == null) {
            return false;
        }
        return "length".equalsIgnoreCase(response.getResult().getMetadata().getFinishReason());
    }

    /**
     * 截断处理钩子：默认抛异常（Writer/Reviewer 不能交付残缺结果）；
     * 可返回部分文本的 Agent（如 Analyst）覆盖此方法并附加未完成标记。
     */
    protected String onTruncated(String partialText) {
        throw new LlmOutputTruncatedException(name(), partialText);
    }

    /**
     * 单次 LLM 调用的最大输出 token 数，子类可覆盖
     */
    protected int maxTokens() {
        return 8192;
    }

    /**
     * 系统提示词，由子类定制
     */
    protected String systemPrompt(String task) {
        return "";
    }

    /**
     * 用户提示词，由子类定制
     */
    protected String userPrompt(String task) {
        return task;
    }

    @Override
    public ChatClient chatClient() {
        return this.chatClient;
    }
}
