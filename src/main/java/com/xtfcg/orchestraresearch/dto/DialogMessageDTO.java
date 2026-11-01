package com.xtfcg.orchestraresearch.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DialogMessageDTO {

    public static final String TYPE_SERVER = "server";
    /** 思考过程（ReAct 每步推送，步级粒度） */
    public static final String TYPE_THINKING = "thinking";
    /** 生成文本增量（token 级流式，客户端按 streamId 拼接） */
    public static final String TYPE_STREAM = "stream";
    /** 流程状态（进度、重试提示等） */
    public static final String TYPE_STATUS = "status";
    /** 最终结果（任务/报告产物） */
    public static final String TYPE_RESULT = "result";
    /** 错误信息 */
    public static final String TYPE_ERROR = "error";
    /** 任务结束标记 */
    public static final String TYPE_END = "end";

    // 消息类型
    private String type = TYPE_SERVER;
    // 消息内容
    private String text;
    // 图片地址
    private String imageUrl;
    // 文件地址
    private String fileUrl;
    // 链接地址
    private String openUrl;
    // 产生消息的 Agent 名称
    private String agent;
    // Agent 内部步骤序号（ReAct 步级）
    private Integer step;
    // 会话内单调递增序号（跨线程推送的总排序依据）
    private Long seq;
    // 流式批次标识（同一次生成的 stream 消息共享；对应 streamId 的 result 消息为流终止标记）
    private String streamId;
    // 记忆会话标识（客户端生成、跨连接复用；用作 Redis 记忆键，不传时服务端回退到连接 ID）
    private String conversationId;
    // 客户端可选用户标识（跨会话偏好归属；不传/非法时按无 userId 处理）
    private String userId;

}
