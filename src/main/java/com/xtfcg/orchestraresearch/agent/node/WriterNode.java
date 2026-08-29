package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 作家节点
 * <p>
 * 纯生成任务：基于分析结果单轮生成中文 HTML 研究报告。
 * 生成结果经 {@link #extractHtml(String)} 清洗后写入文件存储（{@link FileStorageService}），
 * 以在线预览链接作为结果返回（由规划器消费并最终推送给客户端）。
 * 表格/图表导出等其他格式后续扩展。
 */
@Slf4j
public class WriterNode extends GenerationBaseAgent {

    @Resource
    private FileStorageService fileStorageService;

    public WriterNode(MessageSession messageSession) {
        super(messageSession);
    }

    /**
     * 整篇 HTML 报告是单次调用中最长的输出（数万字符），放宽输出上限避免隐性截断
     */
    @Override
    protected int maxTokens() {
        return 16384;
    }

    @Override
    protected String solve(String task) {
        // 单轮生成 HTML 报告
        var raw = super.solve(task);
        // 清洗输出（剥离 markdown 围栏/前导解释文字），得到纯 HTML
        var html = extractHtml(raw);
        if (StrUtil.isBlank(html)) {
            log.error("[{}] 模型输出为空，无法生成报告", name());
            return "[WriterNode] 生成报告失败：模型输出为空";
        }
        // 写入文件存储，得到在线预览链接
        var uuid = this.fileStorageService.saveFile(html.getBytes(StandardCharsets.UTF_8));
        var openUrl = this.fileStorageService.generateOpenUrl(uuid);
        log.info("[{}] 报告已生成并保存，uuid:{}，预览链接:{}", name(), uuid, openUrl);
        // 将预览链接推送给客户端（type=result；流式模式下 streamId 与生成流一致，作为该流的终止标记，
        // 客户端收到与 streamId 匹配的 result 即清缓冲、改用 openUrl 正式预览）
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_RESULT)
                .agent(this.name())
                .streamId(this.streamId)
                .text(StrUtil.format("报告已生成，点击预览:{}", openUrl))
                .openUrl(openUrl)
                .build());
        // 返回结构化结果：文件ID供 ReviewerNode 读回报告内容，链接供客户端预览
        return formatReportResult(uuid, openUrl);
    }

    /**
     * 组装作家节点的结构化返回结果。
     *
     * @param uuid    报告文件唯一标识
     * @param openUrl 在线预览链接
     * @return 结构化结果文本
     */
    static String formatReportResult(String uuid, String openUrl) {
        return StrUtil.format("报告文件ID:{}\n预览链接:{}", uuid, openUrl);
    }

    @Override
    protected String systemPrompt(String task) {
        return this.promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_SYSTEM);
    }

    @Override
    protected String userPrompt(String task) {
        return StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.FINAL_REPORT_GENERATOR),
                Map.of(Constant.TASK, task));
    }

    /**
     * 清洗 LLM 输出，提取纯 HTML 内容。
     * 处理两类常见污染：```html 围栏、HTML 标签前的前导解释文字。
     *
     * @param raw LLM 原始输出
     * @return 纯 HTML 字符串
     */
    static String extractHtml(String raw) {
        var text = StrUtil.nullToEmpty(raw).trim();
        var lower = text.toLowerCase();

        // 1. 剥离 ```html ... ``` 围栏
        var fenceStart = lower.indexOf("```html");
        if (fenceStart >= 0) {
            var contentStart = text.indexOf('\n', fenceStart) + 1;
            var contentEnd = text.indexOf("```", contentStart);
            if (contentEnd > contentStart) {
                return text.substring(contentStart, contentEnd).trim();
            }
        }

        // 2. 定位 HTML 文档起点，截断前导解释文字
        var doctype = lower.indexOf("<!doctype");
        var htmlStart = lower.indexOf("<html");
        int start;
        if (doctype >= 0 && htmlStart >= 0) {
            start = Math.min(doctype, htmlStart);
        } else {
            start = Math.max(doctype, htmlStart);
        }
        if (start > 0) {
            return text.substring(start).trim();
        }

        // 3. 原样返回
        return text;
    }
}
