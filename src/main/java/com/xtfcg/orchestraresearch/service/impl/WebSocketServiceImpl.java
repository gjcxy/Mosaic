package com.xtfcg.orchestraresearch.service.impl;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.llm.gateway.LlmCallContextHolder;
import com.xtfcg.orchestraresearch.llm.gateway.LlmCallCounter;
import com.xtfcg.orchestraresearch.llm.gateway.LlmTokenCounter;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.message.WSSessionManagement;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import com.xtfcg.orchestraresearch.service.WebSocketService;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
@RequiredArgsConstructor
public class WebSocketServiceImpl implements WebSocketService {

    private final WSSessionManagement wsSessionManagement;
    private final ObservationRegistry observationRegistry;
    private final LlmCallCounter llmCallCounter;
    private final LlmTokenCounter llmTokenCounter;
    private final ExternalCallCounter externalCallCounter;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @Override
    public void enhancedDialog(DialogMessageDTO message, SimpMessageHeaderAccessor headerAccessor) {
        if (StrUtil.isEmpty(message.getText())) {
            log.info("receive empty message!!!");
            return;
        }

        // 获取会话id
        var sessionId = headerAccessor.getSessionId();
        // 根据会话id获取对话对象
        var wsSession = this.wsSessionManagement.sessionDialog(sessionId);
        // 客户端可带跨连接复用的记忆会话标识：同一个 conversationId 的多次连接共享 Redis 记忆
        wsSession.setConversationId(message.getConversationId());
        // 客户端可带用户标识（GLOBAL 偏好归属）；非法/未传时由 WSSession 归一为 null
        wsSession.setUserId(message.getUserId());
        // 会话级并发守卫：上一任务仍在执行时拒绝新消息（不入队），
        // 防两线程共享会话队列乱序消费、双重 clean()、双 Planner 并发污染 Redis 记忆
        if (!wsSession.tryStartTask()) {
            log.warn("session {} 已有任务在执行，丢弃新消息", sessionId);
            wsSession.sendMessage(DialogMessageDTO.builder()
                    .type(DialogMessageDTO.TYPE_STATUS)
                    .text("上一任务仍在执行，请稍候")
                    .build());
            return;
        }
        // 将消息对象写入到会话中
        wsSession.receiveMessages(message);

        // 通过智能体进行业务处理
        var agent = AgentFactory.getAgent(AgentTypeEnum.PLANNING_AGENT).apply(wsSession);
        Runnable src = () -> {
            var start = System.currentTimeMillis();
            var observation = Observation.start("research-task", observationRegistry);
            var contextSessionId = wsSession.getId();
            var contextUserId = wsSession.getUserId();
            LlmCallContextHolder.update(ctx -> ctx.withSession(contextSessionId, contextUserId));
            observation.highCardinalityKeyValue("langfuse.session.id", contextSessionId);
            if (contextUserId != null) {
                observation.highCardinalityKeyValue("langfuse.user.id", contextUserId);
            }
            observation.highCardinalityKeyValue("langfuse.trace.name", "research-task");
            try (var scope = observation.openScope()) {
                try {
                    // 获取客户端发来的消息
                    var rawInput = wsSession.readMessage();
                    // 通过规划agent进行执行
                    var finalResult = agent.solveTask(rawInput);
                    // 取消竞态收尾：取消请求恰在任务自然结束前后抵达时（solve 正常返回但标记已置位），
                    // 按取消处理，不推送 result（半途产物一律不交付）
                    if (wsSession.isCancelled()) {
                        log.info("任务完成前收到取消请求，按取消收尾");
                        pushCancelled(wsSession);
                    } else {
                        log.info("complete with final result:{}", finalResult);
                        // 最终结果与结束标记带类型推送（text 内容保持不变，兼容既有客户端/脚本）
                        wsSession.sendMessage(DialogMessageDTO.builder()
                                .type(DialogMessageDTO.TYPE_RESULT)
                                .text(finalResult)
                                .build());
                        wsSession.sendMessage(DialogMessageDTO.builder()
                                .type(DialogMessageDTO.TYPE_END)
                                .text("任务流程结束")
                                .build());
                    }
                } catch (TaskCancelledException e) {
                    // 协作式取消信号：Agent 循环/流式订阅收到取消请求后抛出（BaseAgent 放行不吞），
                    // 按"任务已取消"收尾——不推送 result、不落记忆（Agent 侧已保证）、不保存半成品
                    log.info("任务已取消（{}）", e.getMessage());
                    pushCancelled(wsSession);
                } finally {
                    // 任务耗时与 LLM 调用量埋点（网关注入的进程级计数增量）
                    var costMs = System.currentTimeMillis() - start;
                    var calls = llmCallCounter.drain();
                    var tokens = llmTokenCounter.drain();
                    var externalCalls = externalCallCounter.drain();
                    log.info("任务完成 耗时:{}s LLM调用次数:{} inputTokens:{} outputTokens:{} 分角色Tokens:{} 外部调用:{}",
                            costMs / 1000.0, calls, tokens.input(), tokens.output(),
                            tokens.byRoleSummary(), externalCalls.summary());
                    wsSession.endTask();
                    wsSessionManagement.clean(sessionId);
                }
            } catch (RuntimeException e) {
                observation.error(e);
                throw e;
            } finally {
                LlmCallContextHolder.clear();
                observation.stop();
            }
        };
        executor.execute(src);
    }

    @Override
    public void cancelDialog(SimpMessageHeaderAccessor headerAccessor) {
        var sessionId = headerAccessor.getSessionId();
        // 直查会话请求取消（会话不存在不新建）；取消标记置位后任务在下一边界自动停止
        var accepted = this.wsSessionManagement.cancelTask(sessionId);
        if (accepted) {
            log.info("session {} 收到取消请求，任务将尽快停止", sessionId);
            this.wsSessionManagement.sessionDialog(sessionId)
                    .sendMessage(DialogMessageDTO.builder()
                            .type(DialogMessageDTO.TYPE_STATUS)
                            .text("已收到停止请求，正在停止当前任务…")
                            .build());
        } else if (this.wsSessionManagement.sessionExists(sessionId)) {
            // 会话存在但无任务在跑（如任务刚结束）：告知无可取消，避免前端误以为已停止
            this.wsSessionManagement.sessionDialog(sessionId)
                    .sendMessage(DialogMessageDTO.builder()
                            .type(DialogMessageDTO.TYPE_STATUS)
                            .text("当前无任务在执行")
                            .build());
        }
        // 会话已被清理（任务结束多时）：无处回执，尽力而为
    }

    /**
     * 取消收尾推送：status 说明取消 + end 结束标记（end 文本保持"任务流程结束"哨兵，兼容既有客户端/脚本收尾判断）
     */
    private void pushCancelled(MessageSession session) {
        session.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_STATUS)
                .text("任务已取消")
                .build());
        session.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_END)
                .text("任务流程结束")
                .build());
    }
}
