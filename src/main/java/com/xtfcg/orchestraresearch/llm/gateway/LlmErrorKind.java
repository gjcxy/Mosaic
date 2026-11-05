package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * LLM 调用错误类别：网关的重试、熔断、降级策略共用一套分类。
 */
public enum LlmErrorKind {
    /** 任务取消/线程中断：不重试、不降级 */
    CANCELLED,
    /** 连接/读取超时 */
    TIMEOUT,
    /** 限流（429/1305/并发） */
    RATE_LIMIT,
    /** 网关瞬时 5xx */
    TRANSIENT,
    /** 鉴权失败：可降级，但不重试 */
    AUTH,
    /** 请求参数错误：默认不重试、不降级 */
    BAD_REQUEST,
    /** 并发闸门等待超时：换模型也无意义，不降级 */
    BUSY,
    /** 未识别异常 */
    UNKNOWN
}
