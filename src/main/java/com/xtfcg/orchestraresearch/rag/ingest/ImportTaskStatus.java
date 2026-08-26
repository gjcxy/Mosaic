package com.xtfcg.orchestraresearch.rag.ingest;

/**
 * 知识导入任务状态机
 */
public enum ImportTaskStatus {

    /** 已提交，等待线程池调度 */
    PENDING,

    /** 解析/分块/嵌入/入库进行中 */
    RUNNING,

    /** 导入成功 */
    SUCCESS,

    /** 导入失败（错误信息见 errorMsg，落库后下次启动可自动重试） */
    FAILED
}
