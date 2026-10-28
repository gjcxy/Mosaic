package com.xtfcg.orchestraresearch.memory.working;

/**
 * 工作记忆分区 ID 约定：root 一个、串行每节点一个、并行批内每个子任务派生独立 ID。
 */
public final class GroupIdAllocator {

    public static final String ROOT = "root";
    public static final String TERMINAL = "__terminal__";

    private GroupIdAllocator() {
    }

    public static String root() {
        return ROOT;
    }

    public static String serial(int ordinal) {
        return "solo#" + ordinal;
    }

    public static String parallel(String batchId, int subTaskIndex) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId is blank");
        }
        if (subTaskIndex < 0) {
            throw new IllegalArgumentException("subTaskIndex < 0");
        }
        return batchId + "#" + subTaskIndex;
    }
}
