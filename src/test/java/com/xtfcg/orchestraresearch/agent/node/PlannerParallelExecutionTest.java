package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.BaseAgent;
import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ReActConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * PlannerNode 并行采集批执行单元测试（纯单元测试，不启动 Spring 上下文）：
 * 1. 同 (round, groupId) 的节点并发执行（CountDownLatch 证明同时进入，串行实现会超时失败）
 * 2. 无 groupId / 空 groupId 节点每次仅执行一个（串行语义）
 * 3. 并行批之后的依赖节点被推迟到下一轮（"先采集后分析"不被破坏）
 * 4. maxBatch 上限切分并行批
 * 5. done 防呆：仍有未执行子任务时拒绝结束，执行完成后才放行
 * 6. 单轮单 action 闸门已拆除（isStatusSignificantChanged=false）
 */
class PlannerParallelExecutionTest {

    /** 捕获型会话：收集所有推送的 DTO（含并行进度 STATUS） */
    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

        @Override
        public String getId() {
            return "test-session";
        }

        @Override
        public void sendMessage(String msg) {
            sent.add(DialogMessageDTO.builder().type(DialogMessageDTO.TYPE_SERVER).text(msg).build());
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
            sent.add(messageDTO);
        }

        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }
    }

    /** 可取消捕获型会话：isCancelled 跟随手动 cancel 翻转 */
    static class CancellableSession extends CapturingSession {
        private volatile boolean cancelled;

        void cancel() {
            this.cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return this.cancelled;
        }
    }

    /** 测试替身：solve 直接抛异常，验证 BaseAgent 吞异常后的失败标记 */
    static class FailingAgent extends BaseAgent {
        @Override
        protected String solve(String task) {
            throw new IllegalStateException("boom");
        }

        @Override
        public ChatClient chatClient() {
            return null;
        }
    }

    /** 测试替身：executeNode 记录执行顺序；entered 非 null 时等待批内同伴进入以证明并发 */
    static class TestPlanner extends PlannerNode {
        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch entered;

        TestPlanner(MessageSession session) {
            super(session);
        }

        @Override
        protected void executeNode(SubTaskNode node) {
            order.add("enter:" + node.getSubTask());
            if (entered != null) {
                entered.countDown();
                try {
                    // 串行执行时第二个节点永远等不到同伴进入 → 3s 后抛异常，测试失败
                    if (!entered.await(3, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("并行批未并发执行：等待同伴进入超时（可能被串行执行）");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("并行测试被中断", e);
                }
            }
            node.setResult("result-of-" + node.getSubTask());
            order.add("exit:" + node.getSubTask());
        }
    }

    private TestPlanner newPlanner(MessageSession session) {
        var planner = new TestPlanner(session);
        ReflectionTestUtils.setField(planner, "parallelEnabled", true);
        ReflectionTestUtils.setField(planner, "maxBatch", 3);
        ReflectionTestUtils.setField(planner, "executorCore", 2);
        ReflectionTestUtils.setField(planner, "executorMax", 2);
        ReflectionTestUtils.setField(planner, "executorQueue", 8);
        ReflectionTestUtils.setField(planner, "maxRevisionRounds", 2);
        ReflectionTestUtils.setField(planner, "maxContractRetries", 2);
        return planner;
    }

    @SuppressWarnings("unchecked")
    private List<PlannerNode.SubTaskNode> chainList(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    private void markLastReviewFailed(PlannerNode planner) throws Exception {
        var chain = chainList(planner);
        chain.get(chain.size() - 1).setSummary("审核结果: passed=false, score=68");
    }

    private int executedIndex(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("executedIndex");
        field.setAccessible(true);
        return field.getInt(planner);
    }

    private String finalResult(PlannerNode planner) throws Exception {
        Field field = ReActBaseAgent.class.getDeclaredField("finalResult");
        field.setAccessible(true);
        return (String) field.get(planner);
    }

    private String invokeDone(PlannerNode planner, boolean success, String text) throws Exception {
        Method method = PlannerNode.class.getDeclaredMethod("done", Map.class);
        method.setAccessible(true);
        Map<String, Object> params = new HashMap<>();
        params.put("success", success);
        params.put("text", text);
        return (String) method.invoke(planner, params);
    }

    @Test
    void sameGroupBatchExecutesConcurrently() throws Exception {
        var session = new CapturingSession();
        var planner = newPlanner(session);
        planner.entered = new CountDownLatch(2);
        planner.generateNext("researcherAgent", "采集A", 4, "g1");
        planner.generateNext("researcherAgent", "采集B", 4, "g1");

        var batch = planner.executePendingSubTasks();

        assertThat(batch).hasSize(2);
        assertThat(executedIndex(planner)).isEqualTo(2);
        // 两个节点都进入且都退出（并发证明在 executeNode 内：串行会超时抛异常）
        assertThat(planner.order).contains("enter:采集A", "enter:采集B");
        assertThat(planner.order).contains("exit:采集A", "exit:采集B");
        // 结果写回
        assertThat(batch).extracting(PlannerNode.SubTaskNode::getResult)
                .allMatch(r -> r != null && r.startsWith("result-of-"));
        // 并行批前后各推一条进度 STATUS
        var texts = session.sent.stream().map(DialogMessageDTO::getText).toList();
        assertThat(texts).contains("开始并行采集 2 个子任务", "2 项子任务采集完成");
    }

    @Test
    void parallelBatchMembersGetDistinctPartitionGroupIds() {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "采集A", 4, "g1");
        planner.generateNext("researcherAgent", "采集B", 4, "g1");

        var batch = planner.executePendingSubTasks();

        assertThat(batch).extracting(PlannerNode.SubTaskNode::getPartitionGroupId)
                .doesNotHaveDuplicates()
                .allMatch(id -> id.startsWith("g1#"));
    }

    @Test
    void serialNodesGetDistinctPartitionGroupIds() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "串行A", 4, null);
        planner.generateNext("researcherAgent", "串行B", 4, null);

        assertThat(chainList(planner)).extracting(PlannerNode.SubTaskNode::getPartitionGroupId)
                .containsExactly("solo#0", "solo#1");
    }

    @Test
    void duplicatePartitionGroupIdIsRejected() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "采集A", 4, "g1");
        planner.generateNext("researcherAgent", "采集B", 4, "g1");
        var chain = chainList(planner);
        chain.get(1).setPartitionGroupId(chain.get(0).getPartitionGroupId());

        org.assertj.core.api.Assertions.assertThatThrownBy(planner::executePendingSubTasks)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("partition groupId collision");
    }

    @Test
    void nodesWithoutGroupIdExecuteSeriallyOnePerRound() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "串行A", 4, null);
        planner.generateNext("researcherAgent", "串行B", 4, null);

        var first = planner.executePendingSubTasks();
        assertThat(first).hasSize(1);
        assertThat(first.get(0).getSubTask()).isEqualTo("串行A");
        assertThat(first.get(0).getResult()).isEqualTo("result-of-串行A");
        assertThat(executedIndex(planner)).isEqualTo(1);

        var second = planner.executePendingSubTasks();
        assertThat(second).hasSize(1);
        assertThat(second.get(0).getSubTask()).isEqualTo("串行B");
        assertThat(executedIndex(planner)).isEqualTo(2);

        assertThat(planner.order).containsExactly("enter:串行A", "exit:串行A", "enter:串行B", "exit:串行B");
    }

    @Test
    void dependentNodeAfterParallelBatchIsDeferredToNextRound() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "采集A", 4, "g1");
        planner.generateNext("researcherAgent", "采集B", 4, "g1");
        // 模型违规：依赖采集结果的 analysis 节点与采集同轮规划——必须被推迟，先采集后分析
        planner.generateNext("analystAgent", "分析A/B", 4, null);

        var first = planner.executePendingSubTasks();
        assertThat(first).extracting(PlannerNode.SubTaskNode::getSubTask)
                .containsExactly("采集A", "采集B");
        assertThat(executedIndex(planner)).isEqualTo(2);
        assertNull(chainList(planner).get(2).getResult(), "依赖节点不得在本轮执行");

        var second = planner.executePendingSubTasks();
        assertThat(second).hasSize(1);
        assertThat(second.get(0).getSubTask()).isEqualTo("分析A/B");
        assertThat(executedIndex(planner)).isEqualTo(3);
    }

    @Test
    void maxBatchCapsParallelGroup() throws Exception {
        var planner = newPlanner(new CapturingSession());
        ReflectionTestUtils.setField(planner, "maxBatch", 2);
        for (int i = 1; i <= 4; i++) {
            planner.generateNext("researcherAgent", "采集" + i, 4, "g1");
        }

        var first = planner.executePendingSubTasks();
        assertThat(first).extracting(PlannerNode.SubTaskNode::getSubTask)
                .containsExactly("采集1", "采集2");

        var second = planner.executePendingSubTasks();
        assertThat(second).extracting(PlannerNode.SubTaskNode::getSubTask)
                .containsExactly("采集3", "采集4");
        assertThat(executedIndex(planner)).isEqualTo(4);
    }

    @Test
    void doneRefusesWhileUnexecutedNodesPending() throws Exception {
        var planner = newPlanner(new CapturingSession());
        ReflectionTestUtils.setField(planner, "reActConfig", new ReActConfig());
        planner.generateNext("researcherAgent", "未执行任务", 4, null);

        // 未执行子任务存在时 done 被拒绝，循环不结束
        var result = invokeDone(planner, true, "规划完成");
        assertThat(result).contains("尚未执行");
        assertNull(finalResult(planner));

        // 执行完成后 done 放行
        planner.executePendingSubTasks();
        var result2 = invokeDone(planner, true, "规划完成");
        assertThat(result2).isEqualTo("规划已结束");
        assertThat(finalResult(planner)).isEqualTo("规划完成");
    }

    @Test
    void emptyGroupIdNormalizedToNullAndRoundsRecorded() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("researcherAgent", "无分组", 4, null);
        planner.generateNext("researcherAgent", "空串分组", 4, ""); // 空串归一为 null（串行）

        var chain = chainList(planner);
        assertThat(chain).hasSize(2);
        assertThat(chain.get(0).getGroupId()).isNull();
        assertThat(chain.get(1).getGroupId()).isNull();
        // 同轮规划：round 均为当前规划步数
        assertThat(chain.get(0).getRound()).isEqualTo(chain.get(1).getRound()).isEqualTo(1);

        // 未分组 → 每次仅执行一个
        var batch = planner.executePendingSubTasks();
        assertThat(batch).hasSize(1);
        assertThat(batch.get(0).getSubTask()).isEqualTo("无分组");
    }

    @Test
    void revisionGuardBlocksThirdRevisionRound() throws Exception {
        var planner = newPlanner(new CapturingSession());
        // 初始撰写 + 审核失败 + 返修1 + 审核失败 + 返修2 + 审核失败 = 已用 2 轮返修
        planner.generateNext("writerAgent", "撰写报告", 4, null);
        planner.generateNext("reviewerAgent", "审核1", 4, null);
        markLastReviewFailed(planner);
        planner.generateNext("writerAgent", "返修1", 4, null);
        planner.generateNext("reviewerAgent", "审核2", 4, null);
        markLastReviewFailed(planner);
        planner.generateNext("writerAgent", "返修2", 4, null);
        planner.generateNext("reviewerAgent", "审核3", 4, null);
        markLastReviewFailed(planner);

        // 第 3 次返修被拦截：返回提示、不新增节点
        var blocked = planner.generateNext("writerAgent", "返修3", 4, null);
        assertThat(blocked).contains("返修次数已达上限");
        assertThat(chainList(planner)).hasSize(6);

        // 其他 Agent（再审/采集）不受影响
        var ok = planner.generateNext("researcherAgent", "补充采集", 4, null);
        assertThat(ok).doesNotContain("返修次数已达上限");
        assertThat(chainList(planner)).hasSize(7);
    }

    @Test
    void revisionGuardAllowsUpToConfiguredRounds() throws Exception {
        var planner = newPlanner(new CapturingSession());
        planner.generateNext("writerAgent", "撰写报告", 4, null);
        planner.generateNext("reviewerAgent", "审核1", 4, null);
        markLastReviewFailed(planner);
        planner.generateNext("writerAgent", "返修1", 4, null);
        planner.generateNext("reviewerAgent", "审核2", 4, null);
        markLastReviewFailed(planner);

        // 第 2 次返修（上限内）放行，正常加入链
        var result = planner.generateNext("writerAgent", "返修2", 4, null);
        assertThat(result).doesNotContain("返修次数已达上限");
        assertThat(chainList(planner)).hasSize(5);
    }

    @Test
    void statusChangeGateDisabled() {
        var planner = newPlanner(new CapturingSession());
        // 拆掉"单轮单 action"执行侧闸门：一轮内多个 generateNext 全量执行（并行化前置条件）
        assertThat(planner.isStatusSignificantChanged()).isFalse();
    }

    @Test
    void cancelledPlannerDoesNotDispatchPendingBatch() throws Exception {
        var session = new CancellableSession();
        var planner = newPlanner(session);
        planner.generateNext("researcherAgent", "采集A", 4, "g1");

        // 已收到取消请求：不再派发待执行子任务（协作式取消守卫），游标与链保持不动
        session.cancel();
        var batch = planner.executePendingSubTasks();

        assertThat(batch).isNull();
        assertThat(executedIndex(planner)).isZero();
        assertThat(planner.order).isEmpty();
        assertThat(chainList(planner).get(0).getResult()).isNull();
    }

    @Test
    void agentFailureSetsSubTaskFailed() throws Exception {
        // 使用真实 executeNode（TestPlanner 覆盖了它，无法验证状态判定）
        var planner = new PlannerNode(new CapturingSession());
        ReflectionTestUtils.setField(planner, "targetTask", "目标任务");
        var prompts = org.mockito.Mockito.mock(PromptManagement.class);
        org.mockito.Mockito.when(prompts.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR))
                .thenReturn("target: {targetTask}\nsub: {subTask}\nctx: {context}");
        ReflectionTestUtils.setField(planner, "promptManagement", prompts);

        var original = AgentFactory.AGENT_FUNC_MAP.get(AgentTypeEnum.RESEARCHER_AGENT);
        AgentFactory.AGENT_FUNC_MAP.put(AgentTypeEnum.RESEARCHER_AGENT, session -> new FailingAgent());
        try {
            planner.generateNext("researcherAgent", "失败任务", 4, null);
            planner.executePendingSubTasks();
        } finally {
            if (original == null) {
                AgentFactory.AGENT_FUNC_MAP.remove(AgentTypeEnum.RESEARCHER_AGENT);
            } else {
                AgentFactory.AGENT_FUNC_MAP.put(AgentTypeEnum.RESEARCHER_AGENT, original);
            }
        }

        assertThat(chainList(planner).get(0).getStatus()).isEqualTo(PlanItemStatus.FAILED);
        assertThat(chainList(planner).get(0).getResult()).contains("boom");
    }
}
