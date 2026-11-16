package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Planner 收尾完整性守卫：done.success=true 但报告截断/缺章时拒绝一次；
 * 模型仍坚持结束则按失败收尾，不把残缺报告当成功交付。
 */
class PlannerCompletenessGuardTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String INCOMPLETE_HTML =
            "<html><body><h1>研究报告</h1><p>只有开头，没有结论、建议。</p></body>";
    private static final String COMPLETE_HTML =
            "<html><body><h1>研究背景</h1><h2>核心结论</h2><h2>关键发现</h2>"
                    + "<h2>不足与风险</h2><h2>建议</h2><p>正文内容足够长。</p></body></html>";

    private PlannerNode plannerWithWriterReport(FileStorageService fileStorageService) throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("writerAgent", "撰写报告", 4, null);

        var chain = chainList(planner);
        chain.get(0).setResult("报告文件ID:" + UUID);
        chain.get(0).setStatus(PlanItemStatus.DONE);
        ReflectionTestUtils.setField(planner, "executedIndex", 1);

        var props = new ReportProperties();
        props.setMinChars(10);
        ReflectionTestUtils.setField(planner, "fileStorageService", fileStorageService);
        ReflectionTestUtils.setField(planner, "completenessChecker", new ReportCompletenessChecker(props));
        return planner;
    }

    @SuppressWarnings("unchecked")
    private List<PlannerNode.SubTaskNode> chainList(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    private String invokeDone(PlannerNode planner, boolean success, String text) throws Exception {
        Method done = PlannerNode.class.getDeclaredMethod("done", Map.class);
        done.setAccessible(true);
        return (String) done.invoke(planner, Map.of("success", success, "text", text));
    }

    private String finalResult(PlannerNode planner) throws Exception {
        Field field = ReActBaseAgent.class.getDeclaredField("finalResult");
        field.setAccessible(true);
        return (String) field.get(planner);
    }

    @Test
    void incompleteReportRejectsDoneOnceThenForcesFailure() throws Exception {
        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn(INCOMPLETE_HTML.getBytes(StandardCharsets.UTF_8));
        var planner = plannerWithWriterReport(fileStorageService);

        var first = invokeDone(planner, true, "任务完成");
        assertThat(first).contains("交付物不完整").contains("缺少章节");
        assertThat(finalResult(planner)).isNull();
        assertThat(planner.taskStatus()).isEqualTo(TaskStatus.FAILED);

        // 模型坚持结束：放行，但按失败收尾
        var second = invokeDone(planner, true, "任务完成");
        assertThat(second).isEqualTo("规划已结束");
        assertThat(finalResult(planner)).isEqualTo("任务完成");
        assertThat(planner.taskStatus()).isEqualTo(TaskStatus.FAILED);
    }

    @Test
    void completeReportAllowsDoneAsSuccess() throws Exception {
        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn(COMPLETE_HTML.getBytes(StandardCharsets.UTF_8));
        var planner = plannerWithWriterReport(fileStorageService);

        var result = invokeDone(planner, true, "任务完成");

        assertThat(result).isEqualTo("规划已结束");
        assertThat(finalResult(planner)).isEqualTo("任务完成");
        assertThat(planner.taskStatus()).isEqualTo(TaskStatus.SUCCEEDED);
    }
}
