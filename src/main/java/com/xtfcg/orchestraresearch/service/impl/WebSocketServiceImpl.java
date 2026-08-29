package com.xtfcg.orchestraresearch.service.impl;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.LLMCallRetry;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.WSSessionManagement;
import com.xtfcg.orchestraresearch.service.WebSocketService;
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
            try {
                // 获取客户端发来的消息
                var rawInput = wsSession.readMessage();
                // 通过规划agent进行执行
                var finalResult = agent.solveTask(rawInput);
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
            } finally {
                // 任务耗时与 LLM 调用量埋点（LLMCallRetry 全局计数增量）
                var costMs = System.currentTimeMillis() - start;
                log.info("任务完成 耗时:{}s LLM调用次数:{}", costMs / 1000.0, LLMCallRetry.drainCallCount());
                wsSession.endTask();
                wsSessionManagement.clean(sessionId);
            }
        };
        executor.execute(src);
    }
}
