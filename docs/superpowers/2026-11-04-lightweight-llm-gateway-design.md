# 轻量 LLM 网关层设计计划

> **For agentic workers:** 本文件是设计计划；实施时按第 14 节任务拆分展开为逐步骤执行计划（subagent-driven-development 或 executing-plans）。

> 日期：2026-11-04
> 状态：设计稿（先评审，后实施）
> 关联接缝：`src/main/java/com/xtfcg/orchestraresearch/llm/LlmProvider.java`
> 位置说明：本文件独立于 `docs/superpowers/plans/` 下的记忆模块计划，不改 `STATUS.md`、不合并旧待办。

**Goal:** 在现有 `LlmProvider` 接缝后实现一个进程内轻量 LLM 网关，统一承载模型调用入口、角色路由、熔断、重试收敛、降级链和可观测能力，Agent 与 `AiConfig` 不动。

**Architecture:** 用 `GatewayChatModel` 装饰现有 `ChatModel`，由 `GatewayLlmProvider` 返回给 `AiConfig`；所有 `ChatClient` 调用自然经过网关。网关内部按「角色 → 候选模型链」执行：并发闸门 → 熔断检查 → 候选调用 → 错误分类 → 重试 → 降级到下一候选 → 终结降级。底层 `DeepSeekChatModel` 的 Spring Retry 关闭，保证重试只有网关一层。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Langfuse（OTLP）· OpenTelemetry · Micrometer / Spring Boot Actuator · Reactor · JUnit 5 · Mockito · AssertJ

---

## 1. 背景

当前 LLM 调用链路已经有一个干净的接缝：

- `LlmProvider` 只暴露 `mainAgentModel()` / `planModel()` 两个 `ChatModel`。
- `AiConfig` 用这两个模型构建 `chatClient` / `planChatClient`，Agent 只注入 `ChatClient`。
- `ModelConfig` 从 `agent-model` / `plan-model` 配置构建 `DeepSeekChatModel`。
- `LLMCallRetry` 目前在 6 个调用点（分布在 4 个类）分散承担全局并发闸门、429/5xx 分类、退避重试和调用计数。
- `DeepSeekChatModel` 自身还带一个 Spring `RetryTemplate`，当前未显式关闭。
- `WebSocketConfig` 只使用内存 SimpleBroker，网关不改变这一点。

这带来四个问题：

1. **入口不统一**：重试、限流、计数散落在 `ReActBaseAgent`、`GenerationBaseAgent`、`ReviewerNode`、`MemorySummarizer`，新增调用点容易漏接。
2. **重试可能叠加**：Spring AI 内部重试 + 调用点 `LLMCallRetry` 重试，失败时可能放大请求量和等待时间。
3. **没有熔断/降级**：主模型持续 429/5xx 时，所有任务一起排队重试，没有快速失败和备用模型。
4. **可观测性弱**：只有日志和进程级调用计数，没有按角色/供应商/错误类型的追踪、熔断状态和健康检查；计划接入 Langfuse 补齐全链路观测。

网关层就是把上述横切能力从调用点收敛到一个进程内组件，不引入独立服务、MQ 或额外网络跳数。

## 2. 目标与非目标

### 目标

| 能力 | 设计落点 |
|---|---|
| 统一入口 | `GatewayLlmProvider` 返回 `GatewayChatModel`，所有 `ChatClient` 调用经过网关 |
| 角色路由 | `LlmRole` + `LlmRoute`，按 main / plan 角色选择候选模型链 |
| 熔断 | 每个 `(角色, 候选)` 一个轻量状态机，CLOSED / OPEN / HALF_OPEN |
| 收敛重试 | `LlmRetryPolicy` 单一策略；底层模型关闭内部重试；阻塞调用由网关执行，流式由网关按“首块前可重试”执行 |
| 降级链 | 候选顺序降级；全部失败后按角色选择 `FAIL` 或 `EMPTY` 终结降级 |
| 可观测 | Langfuse（OTLP）trace/generation + 结构化日志 + Actuator 健康检查 + 可选调试端点 |

### 非目标

- 不做独立网关服务、不引入 MQ、不做跨进程调用。
- 不做分布式熔断/分布式限流；单 JVM 内生效，多实例时每实例独立统计。
- 不改 Agent 提示词、ReAct 协议、工具调用 schema。
- 不做语义缓存、模型负载均衡、API Key 轮换 UI。
- 不接管 Tavily / embedding；它们已有自己的降级路径。
- 不自建 Langfuse 服务，也不引入 Langfuse Java SDK 做 tracing；使用 Cloud 或已有实例的 OTLP 入口。
- 不在网关内伪造报告内容；终结降级只允许“空响应/明确失败”，不允许生成假结论。

## 3. 设计原则

1. **零侵入接缝**：`AiConfig`、`Agent`、`MemorySummarizer` 继续用 `ChatClient`，不感知网关存在。
2. **单一重试所有者**：关闭 `DeepSeekChatModel` 的内部 `RetryTemplate`，业务侧不再各自包 `LLMCallRetry`。
3. **只重试可重试错误**：取消、参数错误不重试；认证错误可降级但不重试。
4. **熔断按候选隔离**：主模型熔断不影响备用模型；备用模型失败也不会误伤主模型状态。
5. **降级有边界**：关键角色（规划/写作/审核）全部失败时明确报错；非关键角色（摘要）可返回空响应。
6. **指标低基数、追踪高信息**：Micrometer 指标标签只用 role / candidate / outcome / errorKind；taskId、userId、prompt 只进 Langfuse 的 span 属性/日志，不进指标标签。
7. **可回退**：`xtfcg.ai.gateway.enabled=false` 时完全回到现有 `DefaultLlmProvider` + `LLMCallRetry` 行为。
8. **轻量**：不新增 MQ、不新增独立进程、不强制引入 Resilience4j；熔断器先自研约百行，后续可替换。Langfuse 只通过 OTLP 异步导出，不阻塞业务线程。

## 4. 总体架构

```mermaid
flowchart TD
    A[Agent / ChatClient] --> B[GatewayChatModel<br/>role = main / plan]
    B --> C[LlmGateway<br/>统一策略入口]
    C --> D[LlmBulkhead<br/>全局并发闸门]
    C --> E[LlmRouteResolver<br/>role -> 候选链]
    C --> F[LlmCircuitBreakerRegistry<br/>role + candidate -> breaker]
    C --> G[LlmRetryPolicy<br/>错误分类/退避/重试预算]
    C --> H[LlmMetrics / LlmCallLogger<br/>LlmCallContext]
    C --> I[候选 0: 主模型]
    C --> J[候选 1..N: 备用模型]
    I --> K[DeepSeekChatModel<br/>内部 RetryTemplate = 1 次]
    J --> K
    K --> M[Spring AI Observation<br/>gen_ai.*]
    M --> N[OTel OTLP<br/>Langfuse]
    C --> L[终结降级<br/>FAIL / EMPTY]
```

调用顺序：

```text
ChatClient
  → GatewayChatModel.call/stream
  → 选择 role 的候选链
  → 全局并发闸门（可配置许可数/等待超时）
  → 逐候选：
      熔断器 allowRequest?
      调用候选模型
      成功 → onSuccess + 指标 + 返回
      失败 → 错误分类
             CANCELLED → 直接抛出，不重试/不降级
             可重试 → 退避 + 重试（受预算约束）
             候选耗尽 → 记录指标，进入下一候选
  → 全部候选失败 → 终结降级（FAIL 抛异常 / EMPTY 返回空响应）
```

## 5. 核心组件

| 组件 | 包 | 职责 |
|---|---|---|
| `LlmRole` | `llm` | 角色枚举：`MAIN_AGENT`、`PLAN_AGENT`，预留扩展 |
| `GatewayLlmProvider` | `llm.gateway` | 实现 `LlmProvider`，返回两个 `GatewayChatModel` |
| `GatewayChatModel` | `llm.gateway` | `ChatModel` 装饰器，只做角色绑定和委托 |
| `LlmGateway` | `llm.gateway` | 策略引擎：候选选择、重试、熔断、降级、指标 |
| `LlmRoute` | `llm.gateway` | 角色对应的有序候选链与终结降级策略 |
| `LlmCandidate` | `llm.gateway` | 候选标识、`ChatModel`、是否主模型、是否支持流式 |
| `LlmErrorKind` / `LlmErrorClassifier` | `llm.gateway` | 错误分类，复用现有 429/5xx 特征串 |
| `LlmRetryPolicy` | `llm.gateway` | 每类错误的重试次数、退避、抖动、`Retry-After`、重试预算 |
| `LlmBulkhead` | `llm.gateway` | 全局并发许可，替代 `LLMCallRetry` 的静态 `Semaphore` |
| `LlmCircuitBreaker` / `InMemoryLlmCircuitBreaker` | `llm.gateway` | 单候选熔断状态机 |
| `LlmCircuitBreakerRegistry` | `llm.gateway` | 按 `(role, candidateId)` 管理熔断器 |
| `LlmGatewayProperties` | `llm.gateway` | `@ConfigurationProperties`，绑定 `xtfcg.ai.gateway.*` |
| `ChatModelFactory` / `DeepSeekChatModelFactory` | `llm.gateway` | 构建备用模型，关闭内部重试 |
| `LlmMetrics` | `llm.gateway` | 本地 Micrometer 计数器/计时器/Gauge |
| `LlmCallCounter` | `llm.gateway` | 进程级调用计数，供任务结束日志使用 |
| `LlmCallLogger` | `llm.gateway` | 结构化调用日志，记录 callId/role/candidate/attempt/latency |
| `LlmCallContext` / `LlmCallContextHolder` | `llm.gateway` | 任务/会话/用户/尝试元数据，ThreadLocal + 并行线程传播 |
| `ChatModelCompletionContentObservationFilter` | `llm.gateway` | 把 prompt/completion 写入 `gen_ai.prompt` / `gen_ai.completion`，供 Langfuse 展示 |
| `LlmGatewayObservationFilter` | `llm.gateway` | 把 `langfuse.session.id`、`langfuse.user.id`、`llm.gateway.*` 写入 Observation |
| `LangfuseProperties` / `LangfuseTracingConfig` | `llm.gateway` | 绑定 `langfuse.*`，创建带 Basic Auth 的 `OtlpHttpSpanExporter` |
| `LlmGatewayException` | `llm.gateway` | 全部候选失败时的统一异常 |
| `LlmGatewayHealthIndicator` | `llm.gateway` | Actuator 健康检查，展示熔断状态 |
| `LlmGatewayConfig` | `llm.gateway` | 条件装配、Bean 创建、配置校验 |

## 6. 关键接口

### 6.1 角色与接缝

```java
public enum LlmRole {
    MAIN_AGENT("main-agent"),
    PLAN_AGENT("plan-agent");

    private final String configKey;
    LlmRole(String configKey) { this.configKey = configKey; }
    public String configKey() { return configKey; }
}
```

`LlmProvider` 暂不改变，保持现有二方法接缝：

```java
public interface LlmProvider {
    ChatModel mainAgentModel();
    ChatModel planModel();
}
```

后续要增加 `JUDGE`、`MEMORY_SUMMARY` 等细粒度角色时，可在 `LlmProvider` 增加默认方法：

```java
default ChatModel model(LlmRole role) {
    return switch (role) {
        case MAIN_AGENT -> mainAgentModel();
        case PLAN_AGENT -> planModel();
    };
}
```

角色与现有调用方的映射：

| 角色 | 现有 ChatClient | 典型调用方 |
|---|---|---|
| `MAIN_AGENT` | `chatClient`（`agent-model`） | Researcher、Analyst、Writer 等执行/生成 Agent |
| `PLAN_AGENT` | `planChatClient`（`plan-model`） | Planner、Reviewer、MemorySummarizer |

本期不接线新的角色方法，避免 Agent 注入关系变化。

### 6.2 网关 Provider 与装饰器

```java
@Component
@ConditionalOnProperty(
        prefix = "xtfcg.ai.gateway",
        name = "enabled",
        havingValue = "true")
public class GatewayLlmProvider implements LlmProvider {

    private final ChatModel mainAgentModel;
    private final ChatModel planModel;

    public GatewayLlmProvider(LlmGateway gateway,
                              @Qualifier(ModelConfig.MAIN_AGENT) ChatModel main,
                              @Qualifier(ModelConfig.PLAN_AGENT) ChatModel plan) {
        this.mainAgentModel = new GatewayChatModel(LlmRole.MAIN_AGENT, gateway, main);
        this.planModel = new GatewayChatModel(LlmRole.PLAN_AGENT, gateway, plan);
    }

    @Override
    public ChatModel mainAgentModel() { return mainAgentModel; }

    @Override
    public ChatModel planModel() { return planModel; }
}
```

```java
public final class GatewayChatModel implements ChatModel {

    private final LlmRole role;
    private final LlmGateway gateway;
    private final ChatModel primary;

    @Override
    public ChatResponse call(Prompt prompt) {
        return gateway.call(role, prompt);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return gateway.stream(role, prompt);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return primary.getDefaultOptions();
    }
}
```

`DefaultLlmProvider` 增加条件，作为 kill switch 实现：

```java
@Component
@ConditionalOnProperty(
        prefix = "xtfcg.ai.gateway",
        name = "enabled",
        havingValue = "false",
        matchIfMissing = true)
public class DefaultLlmProvider implements LlmProvider {
    // 现有实现不变
}
```

> 建议第一版 `enabled=false` 发布；验证通过后再改默认 `true`，保留一键回退。

### 6.3 网关对外接口

```java
public interface LlmGateway {
    ChatResponse call(LlmRole role, Prompt prompt);
    Flux<ChatResponse> stream(LlmRole role, Prompt prompt);
    GatewaySnapshot snapshot();
}
```

`GatewaySnapshot` 只读，供健康检查和调试端点使用：

```java
public record GatewaySnapshot(
        Map<LlmRole, List<CandidateSnapshot>> routes,
        long totalCalls,
        long totalRetries,
        long totalFallbacks) {
}

public record CandidateSnapshot(
        String id,
        boolean primary,
        String circuitState,
        long openUntilEpochMs,
        String lastFailure) {
}
```

### 6.4 候选与路由

```java
public record LlmCandidate(
        String id,
        ChatModel model,
        boolean primary,
        boolean streamingCapable) {
}

public record LlmRoute(
        LlmRole role,
        List<LlmCandidate> candidates,
        TerminalDegradation terminalDegradation) {
}

@FunctionalInterface
public interface TerminalDegradation {
    ChatResponse degrade(LlmRole role, Prompt prompt, List<LlmAttemptFailure> failures);
}

public record LlmAttemptFailure(
        String candidateId,
        LlmErrorKind kind,
        int attempts,
        Throwable cause) {
}

public interface LlmStreamRetryListener {
    void onRetry(int attempt, int maxAttempts, LlmErrorKind kind, long backoffMs);
}
```

内置两种终结降级：

- `FAIL`：抛出 `LlmGatewayException`，关键角色默认。
- `EMPTY`：返回空文本 `ChatResponse`，供摘要等非关键角色使用；调用方已有“空摘要保留原文”的兜底。

### 6.5 调用计数

```java
public interface LlmCallCounter {
    void increment();
    long drain();
}
```

网关在每次候选调用（含重试）前 `increment()`；`WebSocketServiceImpl` 在任务结束时 `drain()`，沿用现有“任务耗时 + LLM 调用次数”日志。计数是进程级增量，和现有 `LLMCallRetry.drainCallCount()` 语义一致；并发任务下不是严格单任务归属，这一点在日志说明中保留。

## 7. 配置

```yaml
xtfcg:
  ai:
    gateway:
      # 灰度期默认关闭；验证通过后改 true
      enabled: false

      bulkhead:
        # 替代 LLMCallRetry 的全局并发闸门
        max-concurrent-calls: 2
        acquire-timeout-ms: 30000

      retry:
        rate-limit-max-attempts: 6
        transient-max-attempts: 3
        timeout-max-attempts: 3
        unknown-max-attempts: 2
        initial-backoff-ms: 1000
        max-backoff-ms: 20000
        jitter: true
        honor-retry-after: true
        budget:
          enabled: true
          permits-per-minute: 60

      circuit-breaker:
        sliding-window-size: 20
        minimum-calls: 5
        failure-rate-threshold: 0.5
        open-seconds: 30
        half-open-permits: 1

      roles:
        main-agent:
          candidates:
            - id: primary
              primary: true
            - id: ark-main-fallback
              base-url: https://ark.cn-beijing.volces.com/api/
              api-key: ${AGENT_API_KEY:}
              model-name: deepseek-v4-flash-ga-260731
              completions-path: /v3/chat/completions
              stream: false
          terminal-degradation: FAIL

        plan-agent:
          candidates:
            - id: primary
              primary: true
            - id: ark-plan-fallback
              base-url: https://ark.cn-beijing.volces.com/api/
              api-key: ${AGENT_API_KEY:}
              model-name: deepseek-v4-pro-260425
              completions-path: /v3/chat/completions
              stream: false
          terminal-degradation: FAIL
```

对应属性类（节选）：

```java
@Data
@ConfigurationProperties(prefix = "xtfcg.ai.gateway")
public class LlmGatewayProperties {
    private boolean enabled;
    private Bulkhead bulkhead = new Bulkhead();
    private Retry retry = new Retry();
    private CircuitBreaker circuitBreaker = new CircuitBreaker();
    private Map<String, Role> roles = new LinkedHashMap<>();

    @Data
    public static class Role {
        private List<LlmCandidateProperties> candidates = new ArrayList<>();
        private String terminalDegradation = "FAIL";
    }
}

@Data
public class LlmCandidateProperties {
    private String id;
    private boolean primary;
    private String baseUrl;
    private String apiKey;
    private String modelName;
    private String completionsPath;
    private boolean stream;
    private long timeoutMs = 60000;
}
```

配置规则：

- `primary: true` 表示使用 `ModelConfig` 已有的 `mainAgentModel` / `planModel`，不重复配置 base-url。
- 备用候选缺 `api-key` 或 `base-url` 时，启动日志 WARN 并跳过该候选，不阻断应用启动。
- 同一角色的候选 `id` 必须唯一；无候选时启动失败（说明配置错误）。
- 未配置的角色自动生成“仅主候选”的路由，不阻断启动；这样未来新增角色可以先跑通再接备用模型。
- `terminal-degradation` 只支持 `FAIL` / `EMPTY`；未知值启动失败。
- `stream: false` 的候选只用于阻塞调用；流式调用需要备用时，网关调用其 `call()` 后包成单元素 `Flux`，并在指标中标记 `degraded_stream=true`。

## 8. 错误分类与重试收敛

### 8.1 错误分类

从 `LLMCallRetry` 提取特征串到 `LlmErrorClassifier`，两类调用点共用一套判断：

| 类型 | 触发特征 | 最大尝试次数（含首次） | 计入熔断 | 允许降级 |
|---|---|---|---|---|
| `CANCELLED` | `TaskCancelledException`、`InterruptedException` | 1 次（不重试） | 否 | 否 |
| `RATE_LIMIT` | 429、1305、并发、rate limit、too many requests、retry-after、rpm/tpm/qps | 最多 6 次 | 是 | 是 |
| `TRANSIENT` | 500/502/503/504、internal server error、bad gateway、service unavailable | 最多 3 次 | 是 | 是 |
| `TIMEOUT` | socket timeout、read timeout、timed out、timeout、gateway timeout | 最多 3 次 | 是 | 是 |
| `AUTH` | 401/403、invalid api key、unauthorized | 1 次（不重试） | 是 | 是 |
| `BAD_REQUEST` | 400/422、invalid model、missing parameter | 1 次（不重试） | 否 | 默认否，可按角色开启 |
| `BUSY` | 网关并发闸门等待超时 | 1 次（不重试） | 否 | 否（降级只会继续抢许可） |
| `UNKNOWN` | 其他异常 | 2 次（1 次重试） | 是 | 是 |

分类优先级固定为 `CANCELLED → TIMEOUT → RATE_LIMIT → TRANSIENT → AUTH → BAD_REQUEST → UNKNOWN`，避免 `gateway timeout` 先命中 `TRANSIENT` 的特征串。`LlmGatewayException` 自带 `LlmErrorKind`，分类器优先读取它，再走字符串特征匹配。

`BUSY` 不降级：并发闸门是全局的，切到备用模型仍然要抢同一个许可，降级只会放大等待。

### 8.2 重试策略

`LlmRetryPolicy` 负责：

- `maxAttempts(kind)`：按错误类型返回次数。
- `backoffMs(attempt, kind, cause)`：指数退避 + 全抖动；优先解析异常消息里的 `Retry-After`，并受 `max-backoff-ms` 封顶。
- `tryConsumeBudget(role, candidateId)`：按角色/候选的令牌桶消耗重试预算；预算耗尽后不再重试，直接进入下一候选或终结降级。
- `sleep(ms)`：可注入 `LongConsumer`，单测用假 sleeper 避免真实等待。

**关键：关闭底层模型的内部重试。** `ModelConfig.buildByConfig` 与新的 `DeepSeekChatModelFactory` 都必须设置：

```java
RetryTemplate noRetry = RetryTemplate.builder()
        .maxAttempts(1)
        .build();
DeepSeekChatModel.builder()
        .deepSeekApi(api)
        .defaultOptions(options)
        .retryTemplate(noRetry)
        .build();
```

否则 Spring AI 的 `RetryTemplate` 与网关重试叠加，实际请求次数会变成乘法关系。

### 8.3 阻塞调用的重试流程

```text
for candidate in route.candidates:
    if !breaker(candidate).allowRequest():
        metrics.circuitOpen(role, candidate)
        continue
    for attempt in 1..policy.maxAttempts(kind):
        try:
            response = candidate.model().call(prompt)
            breaker.onSuccess()
            metrics.success(role, candidate, attempt)
            return response
        catch e:
            kind = classify(e)
            if kind == CANCELLED: throw e
            if kind == BUSY: throw new LlmGatewayException(...)
            if breakerFailure(kind): breaker.onFailure()
            metrics.failure(role, candidate, kind, attempt)
            if !retryable(kind) || attempt == maxAttempts: break
            if !policy.tryConsumeBudget(...): break
            policy.sleep(policy.backoffMs(...))
    # 候选耗尽，进入下一候选
return terminalDegradation.degrade(...)
```

### 8.4 流式调用的重试边界

流式不能像阻塞调用一样无条件重放：已经推给客户端的文本如果重放，会出现重复内容。

设计：

- **首块之前**：可重试、可降级。常见 429/5xx 通常发生在建连阶段，此时没有输出，重试安全。
- **首块之后**：不重试、不切换候选，错误直接传播；由上层决定任务失败/续跑。网关仍记录一次失败并更新熔断器。
- 取消（`TaskCancelledException` / Reactor cancel）不计失败、不重试、不降级。
- 重试状态回调：`GatewayChatModel.stream` 通过 Reactor Context 读取可选的 `LlmStreamRetryListener`，在首块前重试时回调：
  - `GenerationBaseAgent` 用 `.contextWrite(ctx -> ctx.put(LlmGateway.RETRY_LISTENER_KEY, listener))` 注册；
  - listener 负责清空已累积文本、推送“生成中断，正在重试…”状态；
  - 未注册 listener 时静默重试，只写日志。
- 备用候选不支持流式时，调用其 `call()` 并发出单个 `ChatResponse`；指标标签 `stream_mode=degraded`。
- 首块判定用 `AtomicBoolean firstChunk`，在 `doOnNext` 置位；`retryWhen` 中检查该标记，已置位则直接 `Mono.error`。

这样流式重试只发生在“安全窗口”内，且重试策略与阻塞调用共用同一个 `LlmRetryPolicy`，达到“策略收敛”。

### 8.5 超时

超时是熔断的前置条件，不能只依赖 HTTP 客户端默认值。设计上给每个候选增加可选 `timeout-ms`（默认 60000）：

- `ChatModelFactory` 构建模型时，为 `RestClient` 设置连接/读取超时，为 `WebClient` 设置响应超时；
- `ModelConfig` 的主模型也走同一工厂，避免主/备超时策略不一致；
- 超时异常归类为 `TIMEOUT`，计入熔断；
- 本期如果时间不够，可先沿用底层客户端默认值，但要在候选配置和日志里保留 `timeout-ms` 字段，后续无需改结构。

## 9. 熔断

### 9.1 状态机

```text
CLOSED ──(窗口样本数 >= minimum-calls && 失败率 >= threshold)──> OPEN
OPEN ──(now >= openedAt + open-seconds)──> HALF_OPEN
HALF_OPEN ──(连续成功 >= half-open-permits)──> CLOSED
HALF_OPEN ──(任一失败)──> OPEN
```

- 每个 `(role, candidateId)` 独立实例，互不影响。
- 滑动窗口记录最近 `sliding-window-size` 次调用的成功/失败；窗口未满 `minimum-calls` 不熔断。
- `CANCELLED`、`BAD_REQUEST`、`BUSY` 不计入失败；`RATE_LIMIT`、`TRANSIENT`、`TIMEOUT`、`AUTH`、`UNKNOWN` 计入。
- `HALF_OPEN` 只放行 `half-open-permits` 个试探请求；成功达到阈值回 `CLOSED`，失败立即回 `OPEN`。
- 时钟通过 `Clock` 注入，单测不真实 sleep。
- 熔断器只保护“候选模型调用”；网关自身代码异常不应触发熔断。

### 9.2 与降级的关系

- 主候选 `OPEN` → 直接跳到下一候选，不等待冷却。
- 所有候选 `OPEN` → 终结降级（关键角色 `FAIL`，非关键角色 `EMPTY`）。
- 冷却后进入 `HALF_OPEN`，放行一个探测请求；成功则恢复主候选，失败则继续备用/失败。
- 健康检查据此给出 `UP` / `DEGRADED` / `DOWN`。

## 10. 降级链

### 10.1 候选降级

```
role: main-agent
  candidate 0: 主模型（agent-model，GLM）
  candidate 1: 备用模型（ARK deepseek-v4-flash）
  terminal: FAIL
```

降级触发条件：

- 主候选熔断打开；
- 主候选重试次数耗尽；
- 主候选认证失败；
- 主候选返回可降级的 5xx/超时。

不降级：

- 用户取消；
- 请求参数错误（默认不降级，避免把调用方 bug 带到备用模型）；
- 并发闸门超时（全局资源问题，换模型无意义）。

### 10.2 终结降级

| 角色 | 终结策略 | 理由 |
|---|---|---|
| `MAIN_AGENT` | `FAIL` | 采集/分析/写作不能凭空编造 |
| `PLAN_AGENT` | `FAIL` | 规划/审核失败必须让任务明确失败或续跑 |
| 未来 `MEMORY_SUMMARY` | `EMPTY` | 摘要失败保留原文，已有兜底 |
| 未来 `JUDGE` | `FAIL` 或调用方兜底 | 机器评估失败时 Reviewer 已有降级 |

网关只负责“传输/模型层”的终结降级，不替代业务层降级。例如 Reviewer 的“机器评估失败 → 仅以结构化审核为准”仍保留在 `ReviewerNode`，网关的 `EMPTY` 只提供空响应。

## 11. 可观测（Langfuse）

### 11.1 分工

- **Langfuse：LLM 调用链主要观测面。** 记录每次任务/每次模型调用的 trace、generation、prompt/completion、token usage、延迟、重试、降级、熔断元数据。
- **Micrometer / Actuator：本地健康与少量运行指标。** Langfuse 是追踪系统，不适合做 readiness/liveness 和本地告警；`LlmGatewayHealthIndicator`、基础调用计数继续保留。
- **日志：** 每行带 `traceId` / `spanId`，与 Langfuse 里的 trace 关联；不在日志里重复大段 prompt/completion。

接入方式采用 Langfuse 官方推荐路线：**Spring AI Observation → Micrometer Observation → OpenTelemetry → OTLP → Langfuse**。不引入 Langfuse Java SDK 做 tracing（官方明确 Java SDK 更适合 prompt 管理/读取数据，tracing 推荐 OTel）。

```text
Agent / ChatClient
  → DeepSeekChatModel（Spring AI ChatModel observation，gen_ai.* 属性）
  → Micrometer Observation / micrometer-tracing-bridge-otel
  → OpenTelemetry SDK
  → OTLP HTTP/protobuf
  → Langfuse /api/public/otel
```

### 11.2 依赖

```xml
<!-- 本地健康 + Micrometer Observation -->
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>

<!-- Micrometer Observation → OTel bridge -->
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>

<!-- OTel SDK 与 OTLP HTTP exporter（Langfuse 不支持 gRPC） -->
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-sdk</artifactId>
</dependency>
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-exporter-otlp</artifactId>
</dependency>

<!-- 仅测试：断言 span 属性，不需要真实 Langfuse -->
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-sdk-testing</artifactId>
    <scope>test</scope>
</dependency>
```

版本处理：

- 如果使用 `opentelemetry-spring-boot-starter` 自动装配，按 Langfuse 官方指南引入 `io.opentelemetry.instrumentation:opentelemetry-instrumentation-bom`（官方示例为 2.17.0），并与 Spring Boot 3.5.14 做一次 `mvn dependency:tree` 校验。
- 本项目已经手动构建 `DeepSeekChatModel`，无论选哪种装配方式，都必须把 `ObservationRegistry` 传入模型：

```java
DeepSeekChatModel.builder()
        .deepSeekApi(api)
        .defaultOptions(options)
        .retryTemplate(noRetry)
        .observationRegistry(observationRegistry)
        .build();
```

- 关闭重复的 HTTP client / JDBC 等无关 span，只保留 LLM 与网关 span；具体开关按所选 starter 版本配置，避免 Langfuse 里被 HTTP span 淹没。

### 11.3 配置与密钥

**Langfuse 标准鉴权是 public key + secret key**：`Authorization: Basic base64(publicKey:secretKey)`。已确认 `LANGFUSE_KEY` 是 **secret key**；public key 由 `LANGFUSE_PUBLIC_KEY` 提供，host 由 `LANGFUSE_HOST` 提供。三者缺一，应用会跳过 Langfuse exporter，但正常启动。

为了让应用直接使用 `LANGFUSE_KEY` 而不要求部署方手工拼 Base64，新增 `LangfuseProperties` + `LangfuseTracingConfig`，由应用自己创建 OTLP exporter：

```java
@Data
@ConfigurationProperties(prefix = "langfuse")
public class LangfuseProperties {
    private boolean enabled = true;
    private String host = "https://cloud.langfuse.com";
    private String publicKey;
    private String secretKey;       // 绑定 LANGFUSE_KEY
    private boolean captureContent = true;
}
```

```java
@Configuration
@EnableConfigurationProperties(LangfuseProperties.class)
@ConditionalOnProperty(prefix = "langfuse", name = "enabled", havingValue = "true", matchIfMissing = true)
public class LangfuseTracingConfig {

    @Bean
    @ConditionalOnExpression("'${langfuse.public-key:}' != '' and '${langfuse.secret-key:}' != ''")
    public OtlpHttpSpanExporter langfuseSpanExporter(LangfuseProperties props) {
        var auth = Base64.getEncoder().encodeToString(
                (props.getPublicKey() + ":" + props.getSecretKey())
                        .getBytes(StandardCharsets.UTF_8));
        return OtlpHttpSpanExporter.builder()
                // Langfuse 只支持 HTTP/protobuf，不支持 gRPC
                .setEndpoint(props.getHost() + "/api/public/otel/v1/traces")
                .setTimeout(Duration.ofSeconds(10))
                .addHeader("Authorization", "Basic " + auth)
                .addHeader("x-langfuse-ingestion-version", "4")
                .build();
    }
}
```

`application.yaml`：

```yaml
langfuse:
  enabled: ${LANGFUSE_ENABLED:true}
  host: ${LANGFUSE_HOST:https://cloud.langfuse.com}   # 自建实例换成自己的 host
  public-key: ${LANGFUSE_PUBLIC_KEY:}
  secret-key: ${LANGFUSE_KEY:}                        # 已确认 LANGFUSE_KEY = secret key
  capture-content: ${LANGFUSE_CAPTURE_CONTENT:true}

management:
  tracing:
    sampling:
      probability: ${LANGFUSE_SAMPLING:1.0}   # 开发 1.0；生产建议 0.1~0.2
  endpoints:
    web:
      exposure:
        include: health,metrics,info
  endpoint:
    health:
      show-details: always   # 本地/演示；有安全框架后改 when_authorized

spring:
  ai:
    chat:
      observations:
        log-prompt: true       # 让 Spring AI 记录 prompt
        log-completion: true   # 让 Spring AI 记录 completion
```

关键约束：

- **不要再配置 `management.otlp.tracing.*`**：自定义 `OtlpHttpSpanExporter` Bean 后，Spring Boot 的 OTLP exporter 自动配置会退让（`@ConditionalOnMissingBean`）；两套同时存在会重复导出。
- Langfuse 只支持 HTTP/protobuf，不支持 gRPC；自定义 exporter 已固定使用 HTTP。
- 不要同时导出 metrics/logs 到 Langfuse；只导出 traces（自定义 exporter 只注册 `OtlpHttpSpanExporter`）。
- `LANGFUSE_PUBLIC_KEY` 或 `LANGFUSE_KEY` 为空时，`@ConditionalOnExpression` 不创建 exporter，启动日志 WARN 一次，应用继续启动。
- 不要把 key 写进 yaml 或提交到仓库；统一走环境变量。
- 如果团队更倾向官方 `opentelemetry-spring-boot-starter` 的自动装配，也可以改用 `otel.exporter.otlp.*` + `OTEL_EXPORTER_OTLP_HEADERS`，但只选一种，不能与上面的自定义 exporter 同时启用。

### 11.4 trace / span 结构

建议结构：

```text
trace: research-task
  sessionId = conversationId
  userId    = userId
  input     = 用户研究任务
  metadata  = { taskId, conversationId }

  span: llm.gateway
    role = plan-agent
    candidates = [primary, ark-plan-fallback]
    retryCount = 1
    fallback = false

    generation: gen_ai.chat (Spring AI 自动产生)
      gen_ai.system = zhipu / ark
      gen_ai.request.model = glm-4.7-flash / deepseek-v4-pro
      gen_ai.prompt / gen_ai.completion
      gen_ai.usage.input_tokens / output_tokens
      llm.gateway.role / candidate / attempt / error_kind
      langfuse.session.id / langfuse.user.id
```

- **trace 级别**：由任务入口创建。`WebSocketServiceImpl` 用 `Observation.start("research-task", registry)` 包住整个 `solveTask`，写入 `langfuse.session.id` / `langfuse.user.id` / 输入任务；同时把 `conversationId` / `userId` 放入 `LlmCallContext`。`ReActBaseAgent` 补 `taskId`。如果不想在入口引入 `ObservationRegistry`，第一段 generation 也会自动成为 trace 根，只是 task 耗时和输入需要从 generation 推断。
- **span 级别**：`LlmGateway` 每次 `call` / `stream` 创建一个 `llm.gateway` span，记录角色、候选链、重试次数、是否降级、熔断状态。阻塞调用用 `try (var scope = observation.openScope())`；流式用 `observation.start()`，在 `doFinally` 里 `stop()`。
- **generation 级别**：Spring AI 的 `ChatModel` observation 自动产生；每次候选尝试是一条 generation，重试/降级在 Langfuse 里会表现为同一个 trace 下的多条 generation，便于对比。
- **并行采集**：`PlannerNode` 的并行线程需要显式传播 `LlmCallContext`；用 `LlmCallContextHolder.wrap(Runnable)` 包装 `CompletableFuture.runAsync` 的入参，否则并行子任务的 span 会丢 sessionId/taskId。流式回调在 `subscribe` 前捕获 context，避免 Reactor 线程切换后读不到 ThreadLocal。

### 11.5 内容与元数据过滤器

需要两个 `ObservationFilter`：

1. **`ChatModelCompletionContentObservationFilter`**（官方 demo 同名）
   - 把 `ChatModelObservationContext` 里的请求/响应文本写成 `gen_ai.prompt` / `gen_ai.completion` 高基数属性。
   - 只开 `spring.ai.chat.observations.log-prompt/log-completion` 而不加这个 filter 时，Langfuse 里的 input/output 可能是 null。
   - `langfuse.capture-content=false` 时跳过正文写入，只保留元数据和 token usage。
   - 参考 `langfuse/langfuse-examples/applications/spring-ai-demo` 的实现，按 Spring AI 1.1.2 的 `ChatModelObservationContext` API 调整。

2. **`LlmGatewayObservationFilter`**
   - 从 `LlmCallContextHolder.current()` 读取上下文，写入：
     - `langfuse.session.id`、`langfuse.user.id`、`langfuse.trace.name`
     - `llm.gateway.role`、`llm.gateway.candidate`、`llm.gateway.attempt`、`llm.gateway.max_attempts`
     - `llm.gateway.retry_count`、`llm.gateway.fallback_from`、`llm.gateway.fallback_to`、`llm.gateway.fallback_reason`
     - `llm.gateway.circuit_state`、`llm.gateway.stream_mode`、`llm.gateway.error_kind`
   - 高基数属性只给 Langfuse，不放进 Micrometer 指标标签。

`LlmCallContext` 设计：

```java
public record LlmCallContext(
        String sessionId,
        String userId,
        String taskId,
        String agent,
        String role,
        String candidate,
        int attempt,
        int maxAttempts,
        int retryCount,
        String fallbackFrom,
        String fallbackTo,
        String fallbackReason,
        String circuitState,
        String streamMode,
        LlmErrorKind errorKind) {
}
```

`LlmCallContextHolder` 用 ThreadLocal 保存，提供 `update(...)`（合并当前值，不整体覆盖）、`current/clear` 和 `wrap(Runnable)`；`WebSocketServiceImpl` 先写 sessionId/userId，`ReActBaseAgent` 再补 taskId/agent，避免后者把前者覆盖丢失。`PlannerNode` 负责把上下文传给并行线程，网关在每次候选尝试前更新 candidate/attempt，结束后清理。

### 11.6 隐私、采样与故障隔离

- **内容开关**：`spring.ai.chat.observations.log-prompt/log-completion` 打开会把 prompt/completion 发到 Langfuse；如数据敏感，关闭这两个开关，或让内容 filter 只在 `langfuse.capture-content=true` 时写入正文。元数据、token、延迟仍然保留。
- **采样**：开发 `probability=1.0`；生产建议 0.1~0.2。错误 trace 如需全量，需在 OTel collector 做 tail sampling，本期不做。
- **故障隔离**：OTel exporter 是异步批量发送；Langfuse 不可用只丢 trace，不影响任务。`BatchSpanProcessor` 使用有界队列，队列满时丢 span 并打 WARN，不能阻塞业务线程。
- **优雅关闭**：应用关闭时 flush exporter，避免最后一批 trace 丢失；Spring Boot 关闭 OTel SDK 时会 flush，若自定义 SDK 需显式 `spanProcessor.forceFlush()`。
- **Key 缺失**：`LANGFUSE_PUBLIC_KEY` 或 `LANGFUSE_KEY` 为空时，Langfuse exporter 不创建（`@ConditionalOnExpression` 不满足），WARN 一次，应用继续启动。

### 11.7 本地指标与健康检查

Langfuse 不替代本地健康检查。保留少量 Micrometer 指标：

| 指标 | 类型 | 标签 | 用途 |
|---|---|---|---|
| `llm.gateway.calls` | Counter | `role`, `candidate`, `outcome` | 本地调用量 |
| `llm.gateway.retries` | Counter | `role`, `candidate`, `error_kind` | 本地重试量 |
| `llm.gateway.fallbacks` | Counter | `role`, `from`, `to` | 本地降级量 |
| `llm.gateway.circuit.state` | Gauge | `role`, `candidate` | 0=CLOSED, 1=HALF_OPEN, 2=OPEN |
| `llm.gateway.inflight` | Gauge | `role` | 在途调用数 |

`LlmGatewayHealthIndicator`：

- 所有候选 `CLOSED` → `UP`。
- 存在 `OPEN` 但同角色仍有可用候选 → `DEGRADED`。
- 某角色所有候选 `OPEN` → `DOWN`（关键角色）。
- details 输出每个角色的候选状态、最后一次失败原因（截断）、打开时间。

### 11.8 日志

每次调用一行结构化日志，建议字段：

```text
llm.gateway traceId=... spanId=... callId=... role=plan-agent candidate=primary
attempt=2/3 stream=false latencyMs=1830 outcome=success
```

- 重试：`WARN`，带 `errorKind`、`backoffMs`。
- 降级：`WARN`，带 `from`、`to`、`reason`。
- 熔断：`WARN`，带状态迁移 `CLOSED→OPEN`、失败率、冷却时间。
- 不记录 prompt / response 正文；正文由 Langfuse content filter 和现有 `SimpleLoggerAdvisor` 的调试配置控制。
- `traceId` / `spanId` 由 Micrometer Tracing 写入 MDC，日志格式里带上即可与 Langfuse 互查。

### 11.9 可选调试端点

`xtfcg.ai.gateway.debug-api.enabled=true` 时提供：

```http
GET /api/llm-gateway/status
```

返回 `GatewaySnapshot`：角色 → 候选 → 熔断状态、最近失败、总调用/重试/降级次数。默认关闭，仅本地排障/演示使用。与记忆模块的 debug-api 开关风格一致。

## 12. 并发闸门

现有 `LLMCallRetry` 的全局 `Semaphore` 迁入 `LlmBulkhead`：

- 配置 `xtfcg.ai.gateway.bulkhead.max-concurrent-calls`（默认 2，沿用当前值）。
- `acquire-timeout-ms` 默认 30000；超时抛 `LlmGatewayException(kind=BUSY)`。
- 许可在每次实际候选调用前获取、调用结束（含异常）后释放；阻塞调用用 `finally` 释放，流式调用用 `doFinally`（complete/error/cancel）释放；重试退避期间不占许可。
- 指标 `llm.gateway.inflight`、`llm.gateway.bulkhead.wait`。
- 多实例时每个 JVM 独立许可；后续如需全局配额，可换成 Redis 令牌桶，本期不做。

## 13. 迁移与兼容

### 13.1 阶段划分

**Phase 0：基础抽取（不改变行为）**
- 从 `LLMCallRetry` 提取 `LlmErrorClassifier`，原类保留并委托，现有测试不改。
- `ModelConfig` 构建模型时设置 `RetryTemplate.maxAttempts(1)`。
- 新增 `LlmGatewayProperties` 骨架与配置校验。
- 验证：`mvn -q -DskipTests compile` + `LLMCallRetryTest`。

**Phase 1：网关装饰器（默认关闭）**
- 实现 `LlmGateway` 主候选直通、`GatewayChatModel`、`GatewayLlmProvider`。
- 网关先不重试、不降级，只加日志/熔断观测；指标在 Phase 4 接入。`enabled=false` 默认。
- 验证：现有 Agent 测试全部通过；打开网关后行为与之前一致。

**Phase 2：重试收敛**
- 网关启用阻塞重试与流式首块前重试。
- 移除 `GenerationBaseAgent`、`ReActBaseAgent`、`ReviewerNode`、`MemorySummarizer` 中的 `LLMCallRetry.executeWithRetry` 包装。
- 同时停用 `LLMRateLimitConfig` 对 `LLMCallRetry` 静态闸门的配置，避免网关 bulkhead 与旧闸门双重限流。
- `GenerationBaseAgent` 通过 Reactor Context 注册流式重试 listener，保留“生成中断，正在重试”的客户端提示。
- `WebSocketServiceImpl` 的调用计数改接 `LlmCallCounter`，`LLMCallRetry.drainCallCount()` 作为过渡期兼容门面保留到 Task 9 完成。
- 验证：429/5xx 重试次数符合预期，4xx/取消不重试，流式无重复文本。

**Phase 3：熔断与降级链**
- 启用 `LlmCircuitBreakerRegistry` 与备用候选。
- 配置 ARK 备用模型；缺少 Key 时 WARN 并跳过。
- 验证：主模型持续 429 → 熔断 → 备用成功；冷却后 half-open 恢复。

**Phase 4：可观测收尾（Langfuse）**
- 接入 Spring AI Observation → OTel → Langfuse OTLP；配置环境变量与采样率。
- 加 `ChatModelCompletionContentObservationFilter` 与 `LlmGatewayObservationFilter`，补齐 prompt/completion 与网关元数据。
- 保留本地健康检查、少量 Micrometer 指标、日志字段、可选调试端点。
- README 增加 Langfuse 环境变量、网关配置与排障说明。
- 验证：Langfuse UI 能看到任务 trace、每次尝试的 generation、sessionId/userId、重试/降级元数据；`/actuator/health` 正常。

**Phase 5：灰度**
- 开发环境 `enabled=true`，跑一个完整研究任务 + 一个取消任务。
- 观察 429 率、重试次数、降级次数、P95 延迟。
- 稳定后把默认值改为 `true`，保留 `enabled=false` kill switch。

### 13.2 兼容点

- `LlmProvider` 接口不变，`AiConfig` 不变，Agent 注入不变。
- `DefaultLlmProvider` 保留，作为 `enabled=false` 时的实现；`DefaultLlmProviderTest` 继续有效。
- `LLMCallRetry` 先保留为兼容门面，待 Phase 2 调用点全部迁移后再标记 `@Deprecated`，最后删除或仅保留错误分类。
- `LLMRateLimitConfig` 的 `max-concurrency` / `transient-max-attempts` 迁入网关配置；旧配置项保留一个版本的兼容读取（如果旧值存在则 WARN 提示迁移）。
- `WebSocketServiceImpl` 改接 `LlmCallCounter` 后保持日志字段不变，避免影响排障习惯。

## 14. 实施任务拆分

### Task 1：错误分类抽取

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmErrorKind.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmErrorClassifier.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/LLMCallRetry.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmErrorClassifierTest.java`

**Interfaces:**
- Produces: `LlmErrorKind LlmErrorClassifier.classify(Throwable)`
- Produces: `boolean LlmErrorClassifier.retryable(LlmErrorKind)`
- Produces: `boolean LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind)`

**验收：**
- 429、5xx、timeout、401、400、取消、未知异常分别归类正确。
- `LLMCallRetry` 保留 `isRateLimit` / `isTransient` 私有方法作为委托，`LLMCallRetryTest` 的反射测试不改且全部通过。
- 命令：`mvn -q -Dtest=LlmErrorClassifierTest,LLMCallRetryTest test`

### Task 2：配置与模型工厂

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayProperties.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCandidateProperties.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/ChatModelFactory.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DeepSeekChatModelFactory.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/config/ModelConfig.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayPropertiesTest.java`

**验收：**
- `xtfcg.ai.gateway.*` 绑定正确，缺省值生效。
- `ModelConfig` 复用 `DeepSeekChatModelFactory` 的构建逻辑，主模型和备用模型都使用 `RetryTemplate.maxAttempts(1)`，避免两份 `DeepSeekApi` 构建代码漂移。
- 备用候选缺 Key 时跳过且不阻断启动。
- 命令：`mvn -q -Dtest=LlmGatewayPropertiesTest,DefaultLlmProviderTest test`

### Task 3：熔断器

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCircuitBreaker.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/InMemoryLlmCircuitBreaker.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCircuitBreakerRegistry.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/InMemoryLlmCircuitBreakerTest.java`

**验收：**
- CLOSED → OPEN、OPEN → HALF_OPEN、HALF_OPEN → CLOSED / OPEN 全路径覆盖。
- `Clock` 固定时间测试，不真实 sleep。
- 取消/参数错误不计失败。
- 命令：`mvn -q -Dtest=InMemoryLlmCircuitBreakerTest test`

### Task 4：网关主链路（直通）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGateway.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DefaultLlmGateway.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/GatewayChatModel.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/GatewayLlmProvider.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayConfig.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCallLogger.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCallCounter.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/DefaultLlmProvider.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/GatewayLlmProviderTest.java`

**验收：**
- `enabled=false` 时容器中只有 `DefaultLlmProvider`。
- `enabled=true` 时 `AiConfig` 的两个 `ChatClient` 都绑定 `GatewayChatModel`。
- 主候选直通：同一 `Prompt` 返回同一 `ChatResponse`。
- 每次调用写一行结构化日志，调用计数器递增。
- 命令：`mvn -q -Dtest=LlmGatewayTest,GatewayLlmProviderTest,DefaultLlmProviderTest test`

### Task 5：重试策略与并发闸门

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmRetryPolicy.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmBulkhead.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayException.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DefaultLlmGateway.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmRetryPolicyTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmBulkheadTest.java`

**验收：**
- 429 最多 6 次、5xx 最多 3 次、4xx 不重试、取消不重试。
- 退避有抖动、受 `max-backoff-ms` 封顶、`Retry-After` 优先。
- 重试预算耗尽后停止重试。
- 并发闸门许可数生效，等待超时抛 `BUSY`。
- 命令：`mvn -q -Dtest=LlmRetryPolicyTest,LlmBulkheadTest test`

### Task 6：降级链与终结降级

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCandidate.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmRoute.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/TerminalDegradation.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DefaultLlmGateway.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayConfig.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmFallbackTest.java`

**验收：**
- 主候选 429 耗尽 → 备用候选成功，结果来自备用。
- 主候选熔断 → 直接备用，不再打主候选。
- 全部候选失败 → `FAIL` 抛 `LlmGatewayException`；`EMPTY` 返回空响应。
- 取消不降级。
- 命令：`mvn -q -Dtest=LlmFallbackTest test`

### Task 7：流式重试与降级

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmStreamRetryListener.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DefaultLlmGateway.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/GatewayChatModel.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/GenerationBaseAgent.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/GatewayStreamingTest.java`

**验收：**
- 首块前 429 → 重试成功，输出无重复。
- 首块后错误 → 不重试、不降级，错误原样传播。
- 取消 → 立即结束，不触发重试/降级。
- `GenerationBaseAgent` 收到重试回调时清空累积文本并推送重试状态。
- 备用模型非流式时输出单块，指标标记 `stream_mode=degraded`。
- 命令：`mvn -q -Dtest=GatewayStreamingTest,GenerationBaseAgentStreamTest test`

### Task 8：Langfuse 可观测与本地健康检查

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmMetrics.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayHealthIndicator.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCallContext.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCallContextHolder.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/ChatModelCompletionContentObservationFilter.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayObservationFilter.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LangfuseProperties.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/LangfuseTracingConfig.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DefaultLlmGateway.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/config/ModelConfig.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/llm/gateway/DeepSeekChatModelFactory.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/service/impl/WebSocketServiceImpl.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/PlannerNode.java`
- Modify: `pom.xml`（actuator、micrometer-tracing-bridge-otel、opentelemetry-sdk、opentelemetry-exporter-otlp、opentelemetry-sdk-testing[test]）
- Modify: `application.yaml`（`langfuse.*`、`management.tracing`、`spring.ai.chat.observations`）
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmMetricsTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayHealthIndicatorTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmGatewayObservationFilterTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LlmCallContextTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/gateway/LangfuseTracingConfigTest.java`

**验收：**
- 配置 `LANGFUSE_HOST` / `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_KEY` 后，跑一个研究任务，Langfuse UI 能看到：
  - 一条 `research-task` trace，带 `sessionId=conversationId`、`userId`；
  - 每次模型尝试一条 generation，带 `gen_ai.prompt` / `gen_ai.completion` / token usage；
  - 重试、降级、熔断元数据（`llm.gateway.*`）挂在对应 generation/span 上。
- 缺任一 key 时应用正常启动，Langfuse exporter 关闭，只打一次 WARN。
- `LangfuseTracingConfigTest` 断言：有 key 时 exporter endpoint 为 `.../api/public/otel/v1/traces` 且带 Basic Auth；无 key 时不创建 exporter。
- `SimpleMeterRegistry` 中能看到本地 calls/retries/fallbacks/circuit.state 指标；指标标签不含 taskId/userId/prompt。
- `/actuator/health` 在熔断打开时输出 `DEGRADED` 或 `DOWN`。
- 并行采集线程的 generation 仍带 `langfuse.session.id` / `llm.gateway.role`（验证 `LlmCallContextHolder.wrap` 生效）。
- 命令：`mvn -q -Dtest=LlmMetricsTest,LlmGatewayHealthIndicatorTest,LlmGatewayObservationFilterTest,LlmCallContextTest,LangfuseTracingConfigTest test`

**实现要点：**
- `ChatModelCompletionContentObservationFilter` 参考 Langfuse 官方 `spring-ai-demo`，按 Spring AI 1.1.2 的 `ChatModelObservationContext` API 调整。
- `LlmGatewayObservationFilter` 只写高基数属性给 Langfuse，不写 Micrometer 标签。
- 流式调用在 `subscribe` 前捕获 `LlmCallContext`，`doFinally` 清理；不要在 Reactor 线程里直接读 ThreadLocal。
- Basic Auth 计算抽成 `LangfuseTracingConfig.basicAuth(publicKey, secretKey)` 静态方法，单测直接断言；exporter 请求头可用 MockWebServer 或本地手工冒烟验证。
- 真实 Langfuse 连通性用本地手工冒烟验证；CI 用 `InMemorySpanExporter` 断言 span 属性，不依赖外网。

### Task 9：迁移调用点与计数

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/GenerationBaseAgent.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNode.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/MemorySummarizer.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/config/LLMRateLimitConfig.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/service/impl/WebSocketServiceImpl.java`
- Test: 现有 `LLMCallRetryTest`、`GenerationBaseAgentStreamTest`、`ReviewerNodeModelTest`、`MemorySummarizerTest`、`PlannerParallelExecutionTest`

**验收：**
- 调用点不再直接包 `LLMCallRetry.executeWithRetry`；流式重试由网关与 `LlmStreamRetryListener` 处理。
- 429/5xx 行为与迁移前一致或更好；不出现双重重试。
- 任务结束日志仍有 LLM 调用次数。
- 命令：`mvn -q -Dtest=LLMCallRetryTest,GenerationBaseAgentStreamTest,ReviewerNodeModelTest,MemorySummarizerTest,PlannerParallelExecutionTest test`

### Task 10：文档与灰度

**Files:**
- Modify: `README.md`
- Modify: `application.yaml`
- 可选: `docs/superpowers/2026-11-04-lightweight-llm-gateway-design.md`（回写实施结果）

**验收：**
- README 增加：网关开关、角色、备用模型、Langfuse 环境变量（`LANGFUSE_HOST` / `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_KEY`）、采样率、健康检查、kill switch。
- 开发环境打开网关跑通一个完整研究任务 + 一个取消任务。
- 在 Langfuse UI 确认任务 trace、generation、sessionId/userId、重试/降级元数据；观察 429 与重试次数，确认无异常放大。
- 稳定后默认 `enabled=true`，保留一键回退。

## 15. 测试策略

- **纯单测**：错误分类、退避策略、熔断状态机、路由/降级链、指标标签。用假 `ChatModel` 和假 sleeper/clock，不访问网络。
- **Reactor 测试**：`StepVerifier` 验证流式首块前重试、首块后不重试、取消传播、无重复 chunk。
- **装配测试**：`ApplicationContextRunner` 验证 `enabled=true/false` 时 `LlmProvider` 实现选择、配置绑定、缺少备用 Key 时不阻断启动。
- **OTel 断言**：用 `InMemorySpanExporter` + `opentelemetry-sdk-testing` 断言 span 上有 `gen_ai.prompt`、`langfuse.session.id`、`llm.gateway.role`、`llm.gateway.attempt` 等属性；不依赖真实 Langfuse。
- **回归测试**：现有 Agent/Planner/Reviewer/Memory 测试全部保留；只跑受影响模块，不跑全量。
- **手工冒烟**：启动应用，跑一个研究任务；检查 `/actuator/health`、Langfuse UI 里的 trace/generation、日志中的 traceId/callId/role/candidate/attempt。

推荐定向命令：

```bash
mvn -q -DskipTests compile

mvn -q -Dtest=LlmErrorClassifierTest,LlmRetryPolicyTest,InMemoryLlmCircuitBreakerTest,LlmGatewayTest,GatewayLlmProviderTest,GatewayStreamingTest,LlmFallbackTest,LlmMetricsTest,LlmGatewayHealthIndicatorTest,LlmGatewayObservationFilterTest,LlmCallContextTest,LangfuseTracingConfigTest,LlmGatewayPropertiesTest test

mvn -q -Dtest=DefaultLlmProviderTest,LLMCallRetryTest,GenerationBaseAgentStreamTest,ReviewerNodeModelTest,MemorySummarizerTest,PlannerParallelExecutionTest test
```

## 16. 风险与开放问题

### 风险

1. **备用模型的业务兼容性**：备用模型即使 HTTP 可用，也可能不支持相同的 `tool_choice` / JSON Schema / 流式协议，导致 `AgentOutput` 解析失败。网关只能保证传输层降级，不能保证语义兼容。上线前必须用真实提示词做 canary；关键角色默认 `FAIL`，不强行用备用模型产出。
2. **流式中途失败**：首块后不重试会降低极端情况下的恢复能力，但避免重复文本。若业务不能接受，可在任务层做“整轮重跑”，而不是在流内重放。
3. **Spring AI 内部重试**：必须确认所有 `DeepSeekChatModel` 构建路径都关闭内部 `RetryTemplate`，否则重试次数会乘积放大。这是 Phase 0 的硬验收项。
4. **单实例熔断**：多实例部署时每个 JVM 独立统计，无法全局熔断；本期接受，后续可用 Redis 共享状态。
5. **指标基数**：`candidate` 是配置的有限集合，安全；不要把模型名/URL 动态拼进标签。
6. **Actuator 暴露**：`show-details=always` 仅适合本地/演示；生产应加安全或改为 `when_authorized`。
7. **配置缺 Key**：备用模型 Key 缺失时只 WARN 跳过，不能让应用启动失败；但要在健康检查/日志中明确“备用不可用”。
8. **Langfuse 鉴权是双 Key**：已确认 `LANGFUSE_KEY` 是 secret key；标准 Langfuse 还需要 `LANGFUSE_PUBLIC_KEY` 才能拼出 OTLP Basic Auth。缺 public key 时 Langfuse exporter 不创建。
9. **Langfuse 内容隐私**：打开 prompt/completion 采集会把研究任务、报告片段发给 Langfuse；敏感场景要关闭内容采集或只保留元数据/token/延迟。采样率、保留期、数据出境策略需要确认。
10. **OTel 版本与重复 span**：`micrometer-tracing-bridge-otel`、OTel 版本、Spring Boot 3.5.14 之间要对齐；Spring AI 自身、HTTP client、业务自定义 span 可能重复，需按官方指南关闭不必要 instrumentation，否则 Langfuse 里噪声很大。
11. **Exporter 故障隔离**：Langfuse/OTLP 不可用时不能阻塞任务；使用异步 `BatchSpanProcessor`、有界队列、超时和 WARN 日志，队列满时丢 span 而不是阻塞业务线程。
12. **指标与追踪分工**：Langfuse 不是本地健康检查/告警系统；`/actuator/health` 和少量 Micrometer 指标继续保留，避免把两者混为一谈。

### 开放问题（建议默认值）

- 网关默认开关：建议第一版 `false`，Phase 5 后改 `true`。
- 备用模型：主角色用 ARK `deepseek-v4-flash-ga-260731`，规划/审核用 `deepseek-v4-pro-260425`；Key 用 `AGENT_API_KEY`。
- Langfuse 连接信息：`LANGFUSE_HOST`（Cloud 或自建）、`LANGFUSE_PUBLIC_KEY`、`LANGFUSE_KEY`（已确认 = secret key）。
- Langfuse 采样：开发 1.0；生产建议 0.1~0.2，错误 trace 全量需要 collector 侧 tail sampling。
- 是否采集 prompt/completion：默认开发期开启，生产按数据合规决定；关闭时只保留 `gen_ai.*` 元数据和 token usage。
- 是否给 Reviewer 的 judge/review 拆独立角色：本期不拆，两者共用 `PLAN_AGENT`；后续需要独立熔断时再加 `JUDGE`。
- 是否需要调试 REST：建议先上 Actuator + Langfuse；演示需要时再加 `/api/llm-gateway/status`。
- 是否引入 Resilience4j：本期自研轻量熔断；若后续需要更复杂的滑动窗口/注册中心集成，再替换实现，接口不变。

## 17. 验收清单

- [ ] `LlmProvider` 接缝不变，`AiConfig` / Agent 代码零改动（Phase 1）。
- [ ] `enabled=false` 完全回退到现有行为，现有测试全部通过。
- [ ] 所有 `DeepSeekChatModel` 构建路径使用 `RetryTemplate.maxAttempts(1)`。
- [ ] 阻塞调用：429/5xx 按策略重试，4xx/取消不重试。
- [ ] 流式调用：首块前可重试/降级，首块后不重放，取消立即传播。
- [ ] 熔断器按 `(role, candidate)` 隔离，状态迁移可测。
- [ ] 主候选失败可降级到备用；全部失败按角色 `FAIL` / `EMPTY`。
- [ ] Langfuse 中能看到任务 trace、每次尝试的 generation、sessionId/userId、prompt/completion、token usage、重试/降级/熔断元数据。
- [ ] 缺 Langfuse key 时应用正常启动、只 WARN；Langfuse 不可用不影响任务。
- [ ] 本地指标、日志、健康检查可查；指标标签低基数。
- [ ] 任务结束日志仍有 LLM 调用次数。
- [ ] README 记录开关、配置、Langfuse 环境变量、采样与回退方式。

---

## 18. 实施状态（2026-11-06 回写）

- Task 1–9 已落地：错误分类抽取、网关配置与模型工厂、熔断器、主链路直通、重试/并发闸门、候选降级与终结降级、流式重试与降级、Langfuse 可观测与健康检查、调用点迁移与计数切换。
- 默认开关：`xtfcg.ai.gateway.enabled` 默认 `true`（`LLM_GATEWAY_ENABLED=false` 为 kill switch）；调用点已不再自行包装 `LLMCallRetry`，关闭网关即同时失去重试/熔断保护。
- 旧配置 `xtfcg.ai.llm.*` 不再生效，仅保留启动期 WARN 提示迁移。
- 待人工验证：配置 `LANGFUSE_HOST` / `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_KEY` 后跑一个完整研究任务 + 一个取消任务，确认 Langfuse UI 中的 `research-task` trace、generation、sessionId/userId、重试/降级/熔断元数据。
- 设计中的可选项未实现：`GET /api/llm-gateway/status` 调试端点；当前排障依赖 `/actuator/health`、Micrometer 指标与结构化日志。
