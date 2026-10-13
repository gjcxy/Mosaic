package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务断点检查点：把 Planner 的内存态（原始任务 + 子任务链 + 执行游标）序列化下来，
 * 任务中断（LLM 5xx / 断线 / 取消 / 进程重启）后可被下一次任务注入上下文实现续跑。
 * <p>
 * 每会话单槽：同一 conversationId 只保留最近一次任务的断点，新任务覆盖旧的。
 */
@Data
public class TaskCheckpoint {

    /** 单个子任务结果在检查点中的截断上限（防 Redis 键膨胀；全量结果本就不落这里） */
    public static final int RESULT_MAX_CHARS = 2000;

    /** 原始任务在检查点中的截断上限 */
    public static final int TASK_MAX_CHARS = 500;

    /** 原始任务（用户最初输入，跨"继续执行任务"多轮保持不变） */
    private String targetTask;
    /** 子任务链快照（各子任务的执行结果在 checkpoint 里截断保存） */
    private List<SubTaskSnapshot> subTaskChain = new ArrayList<>();
    /** 已执行子任务数：链中 [0, executedIndex) 已完成 */
    private int executedIndex;
    /** 是否以 done 正常收尾（true = 已完成任务，不再作为续跑来源注入） */
    private boolean finished;
    /** 最近更新时间（毫秒时间戳） */
    private long updatedAt;

    /** 子任务快照：agent / 子任务描述 / 最大步数 / 执行结果（截断） */
    @Data
    public static class SubTaskSnapshot {
        private String agent;
        private String subTask;
        private int maxStep;
        private String result;
    }

    public static String toJson(TaskCheckpoint checkpoint) {
        return JSONUtil.toJsonStr(checkpoint);
    }

    /**
     * 解析检查点：空串/脏数据返回 null（防御 Redis 中的旧格式或人工改动，不让调用方抛异常）
     */
    public static TaskCheckpoint fromJson(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, TaskCheckpoint.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
