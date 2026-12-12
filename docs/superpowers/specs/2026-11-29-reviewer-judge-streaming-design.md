# Reviewer-Judge 流式调用设计

> 日期：2026-11-29
> 状态：已确认，待实现
> 前置：`benchmark/verify_reviewer16k/verification_2026-11-29.md`（Reviewer 16k 真实验证）

## 1. 背景与问题

2026-11-25 与 2026-11-29 两次真实任务中，Reviewer-Judge 走 plan-model 主候选 kimi-k3.1-pro：

- 连续 3 次**恰好 180.0s** 超时，随后降级 deepseek-v4.1-flash；每次空等约 9 分钟。
- `xtfcg.ai.gateway.roles.*.timeoutMs: 180000` 的注释与实现都只作用于**流式块间空闲**
  （`DefaultLlmGateway.streamCandidate`），非流式阻塞调用在应用层没有超时。
- 三次 180.0s 是供应商对**非流式请求**的硬切；旧 trace 的 20,600-token 输入同样在 180s 被切。
- 定向 canary（2026-11-29）：
  - 同一份 20,600-token Judge 输入，kimi **流式** 343.9s 完成：首个事件 1.8s、推理 10,834 tokens、`finish=stop`、JSON 合法；
  - 本次 5,587-token Judge 输入，kimi 流式 170.0s 完成，`finish=stop`、JSON 合法；非流式下同样被 180s 切断。

结论：**根因是非流式 180s 硬切，不是输入大小**；压缩审核输入不能解决问题（5.6k 输入也超时）。

## 2. 目标与非目标

**目标**
- Reviewer-Judge 改为流式调用并静默聚合，绕开非流式 180s 硬切，保留 kimi 判定质量。
- 保持现有截断语义：`finish_reason=length` 抛 `LlmOutputTruncatedException`，残缺 JSON 不交给 Planner。
- Judge 纳入协作式取消：任务取消后约 100ms 内断开底层 HTTP 流。

**非目标**
- 不调整 `timeoutMs` / 重试次数 / 熔断参数。
- 不压缩审核输入、不拆分审核调用、不更换 Judge 模型、不新增 LLM 角色。
- 不流式化机器评估（`evaluateByBuiltInEvaluators` 实测 45.7s 完成，保持阻塞）。
- 不改变前端消息协议；流式 chunk 不推给客户端。

## 3. 设计

### 3.1 `ReviewerNode.reviewByLLM`

提示词与 `DeepSeekChatOptions.maxTokens(16384)` 保持不变，仅把终止调用换成流式：

```java
var result = collectReviewStream(
        this.planChatClient.prompt()
                .system(system)
                .user(user)
                .options(DeepSeekChatOptions.builder().maxTokens(this.maxTokens()).build())
                .stream()
                .chatResponse(),
        () -> this.messageSession != null && this.messageSession.isCancelled());
if (result.truncated()) {
    return this.onTruncated(result.content());
}
return result.content();
```

### 3.2 静默聚合器

在 `ReviewerNode` 内新增 package-private 静态方法与结果记录，便于同包单测：

```java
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

record ReviewStream(String content, boolean truncated) {
}
```

- 复用 `CancellableStreamCollector.consume`：手动订阅 + 每 100ms 轮询取消标记；取消时 `dispose()` 断开 HTTP 流并抛 `TaskCancelledException`。
- 只拼接 `getText()`（content delta），reasoning chunk 文本为空，不进入审核结果。
- 不持有全部 chunk 列表，避免长推理场景下堆积对象。

### 3.3 错误与网关语义

- **首块前**：网关现有重试/降级逻辑不变；若 kimi 流建立失败或 180s 无任何块，按 `TIMEOUT` 重试，耗尽后降级 deepseek（非流式单块）。
- **首块后**：错误按现有流式契约直接传播，不重试、不降级；`BaseAgent.solveTask` 捕获后标记失败，不会把残缺 JSON 交给 Planner。
- **取消**：`TaskCancelledException` 原样上抛，不推 error，与 Writer/Analyst 流式路径一致。
- **截断**：任一 chunk `finishReason=length` 即视为截断（流式下通常出现在最后一块）。

### 3.4 预期耗时

| Judge 输入 | 非流式（现状） | 流式（设计后） |
|---|---|---|
| 20,600 tokens | 3×180s 后降级 deepseek，约 9.5 分钟 | kimi 约 344s |
| 5,587 tokens | 3×180s 后降级 deepseek，约 9.5 分钟 | kimi 约 170s |

流式期间不向客户端推送 chunk；Planner 子任务状态与既有「机器评估完成」状态仍可见。

## 4. 测试

- 新增 `ReviewerNodeStreamTest`：
  - 多 chunk content 拼接；
  - `finishReason=length` 检测；
  - 订阅前已取消 → `TaskCancelledException`；
  - 流错误原样抛出。
- 更新 `ReviewerNodeModelTest`：
  - 机器评估 mock `planModel.call`，结构化审核 mock `planModel.stream`；
  - 验证两者都走 plan-model、都显式设置 `maxTokens=16384`；agent-model 不参与。
- 更新 `ReviewerNodeInputTest`：同上改为 stream mock，保持 CSS 剥离断言。
- 回归命令：

```bash
mvn -Dtest=ReviewerNodeStreamTest,ReviewerNodeModelTest,ReviewerNodeInputTest,ReviewerNodeCompletenessTest,ReviewerNodeMaxTokensTest,GenerationBaseAgentTruncationTest test
```

## 5. 文档

- `README.md`「主动停止」：Reviewer 结构化审核改为流式可中断；机器评估仍为非流式。
- `README.md`「已知约束」：补充非流式请求受供应商 180s 硬切、Judge 用流式规避。
- `ReviewerNode` 类注释：说明结构化判定走静默流式聚合。

## 6. 风险与回滚

- **流中途失败无降级**：首块后 kimi 断流会导致本次审核失败（任务按失败收尾），不再像非流式超时那样降级。发生概率低；如需要可后续加“流失败 → deepseek 再判一次”。
- **供应商不支持流式**：若某模型流式返回 400，属首块前错误，现有网关会重试并降级 deepseek，不会卡住。
- **日志量**：流式 chunk 由 `SimpleLoggerAdvisor` 记录（DEBUG），默认 INFO 下不刷屏。
- **回滚**：恢复 `reviewByLLM` 的 `.call().chatResponse()` 原实现，并还原测试 mock。

## 7. 验收标准

- 真实任务中 Reviewer-Judge 不再出现连续 3×180s 空等；kimi 流式完成，`finish=stop`、JSON 合法、`max_tokens=16384`。
- 若 kimi 首块前失败，仍能在现有重试后降级 deepseek。
- Judge 运行中取消任务，约 100ms 内停止并推送「任务已取消」。
- 定向测试全绿。
