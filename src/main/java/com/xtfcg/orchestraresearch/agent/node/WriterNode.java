package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import cn.hutool.json.JSONObject;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.agent.ReportContractViolationException;
import com.xtfcg.orchestraresearch.agent.review.EvidenceTableNormalizer;
import com.xtfcg.orchestraresearch.agent.review.EvidenceTableValidator;
import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.agent.review.ReportContract;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.agent.review.RevisionItems;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import com.xtfcg.orchestraresearch.util.OutputParser;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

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
    // 分章节生成开关：默认关闭，开启后先大纲再逐章生成，最后拼进统一 HTML 模板
    @Value("${xtfcg.ai.writer.sectioned-enabled:false}")
    private boolean sectionedEnabled;
    // 大纲最多章节数，防止模型规划过多章节
    @Value("${xtfcg.ai.writer.max-sections:8}")
    private int maxSections = 8;
    // 报告章节契约：返修建议可能要求改结构，逐章生成前补齐必需章节
    @Resource
    private ReportProperties reportProperties;
    // 落盘前契约门禁：必需章节、证据强度表、返修不得回退
    @Resource
    private ReportCompletenessChecker completenessChecker;
    @Resource
    private EvidenceTableValidator evidenceTableValidator;
    // 弱模型 Writer 兜底：违反契约的「强」证据行确定性降为「中」
    @Resource
    private EvidenceTableNormalizer evidenceTableNormalizer;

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
        // 分章节模式：大纲 → 逐章片段 → 统一模板拼接；默认仍走单次整篇生成
        var raw = this.sectionedEnabled ? this.solveSectioned(task) : super.solve(task);
        // 清洗输出（剥离 markdown 围栏/前导解释文字），得到纯 HTML
        var html = extractHtml(raw);
        if (StrUtil.isBlank(html)) {
            log.error("[{}] 模型输出为空，无法生成报告", name());
            return "[WriterNode] 生成报告失败：模型输出为空";
        }
        if (this.evidenceTableNormalizer != null) {
            html = this.evidenceTableNormalizer.normalize(html);
        }
        this.validateReportContract(task, html);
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
     * 落盘前契约门禁：必需章节、证据强度表、返修不得回退、来源链接。
     * 失败抛异常，不保存文件，由 BaseAgent 标记任务失败。
     */
    private void validateReportContract(String task, String html) {
        var problems = new ArrayList<String>();
        var revisionItems = RevisionItems.parse(task);
        if (this.completenessChecker != null) {
            var result = this.completenessChecker.check(html);
            if (!result.passed()) {
                problems.addAll(result.problems());
            }
        }
        if (this.evidenceTableValidator != null) {
            var previousHtml = readPreviousReport(task);
            var text = StrUtil.nullToEmpty(task);
            boolean evidenceGradingRequired = text.contains("证据强度") || text.contains("证据分级")
                    || text.contains("不得回退")
                    || revisionItems.requiresEvidenceTable()
                    || this.evidenceTableValidator.hasStrengthColumn(previousHtml);
            problems.addAll(this.evidenceTableValidator.validate(html, evidenceGradingRequired));
            boolean bodyClaimsStrong = html.contains("强信源支持") || html.contains("具备强信源")
                    || html.contains("强证据支持");
            if (this.evidenceTableValidator.hasStrengthColumn(html)
                    && bodyClaimsStrong
                    && !this.evidenceTableValidator.hasStrongRow(html)) {
                problems.add("正文宣称「强信源支持」，但证据表没有任何「强」证据项");
            }
        }
        for (var item : revisionItems.mustKeep()) {
            switch (item.target().toLowerCase(Locale.ROOT)) {
                case "evidence_table", "required_sections" -> {
                    // 已由证据表校验 / 完整性检查覆盖
                }
                case "source_links" -> {
                    if (!html.contains("http://") && !html.contains("https://")) {
                        problems.add("返修项 " + item.id() + " 要求保留来源链接，但报告没有可点击 URL");
                    }
                }
                default -> log.warn("[{}] 未识别的 must_keep 返修目标: {}", name(), item.target());
            }
        }
        if (html.contains("已补全") && html.contains("链接")
                && !html.contains("http://") && !html.contains("https://")) {
            problems.add("报告声称已补全链接，但没有可点击 URL");
        }
        if (!problems.isEmpty()) {
            throw new ReportContractViolationException(name(), problems);
        }
    }

    /**
     * 读取返修任务引用的上一稿 HTML；没有文件 ID 或读取失败时返回空串。
     */
    private String readPreviousReport(String task) {
        if (this.fileStorageService == null) {
            return "";
        }
        var matcher = Pattern.compile("(?:报告文件ID|文件ID)[:：]\\s*([0-9a-f]{32})")
                .matcher(StrUtil.nullToEmpty(task));
        String id = null;
        while (matcher.find()) {
            id = matcher.group(1);
        }
        if (id == null) {
            return "";
        }
        try {
            var bytes = this.fileStorageService.getFileBytes(id);
            return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            log.warn("[{}] 读取上一稿失败，跳过返修回退校验: {}", name(), id, e);
            return "";
        }
    }

    /**
     * 分章节生成：大纲阻塞调用（不把 JSON 推给客户端），章节流式生成并共享 streamId，
     * 最后拼进统一 HTML 模板。任一章失败/截断都会抛出，由上层按失败处理，不落盘残缺报告。
     */
    private String solveSectioned(String task) {
        var outline = this.generateOutline(task);
        var sectionStreamId = this.name() + "-" + UUID.randomUUID().toString().replace("-", "");
        // 最终 result 消息也要带同一个 streamId，客户端才能清掉章节流缓冲、切到预览
        this.streamId = sectionStreamId;

        var sectionSystem = this.promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_SECTION_SYSTEM);
        var sectionUserTemplate = this.promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_SECTION_USER_TASK);
        var chapters = new ArrayList<String>();
        for (var section : outline.sections()) {
            var sectionUser = StrUtil.format(sectionUserTemplate, Map.of(
                    Constant.TASK, task,
                    "title", outline.title(),
                    "outline", outline.text(),
                    "heading", section.heading(),
                    "focus", section.focus()));
            var fragment = extractHtml(this.solveWithPrompts(
                    sectionSystem, sectionUser, this.modelConfig.isStream(), sectionStreamId));
            if (StrUtil.isBlank(fragment)) {
                throw new IllegalStateException("章节生成失败：内容为空（" + section.heading() + "）");
            }
            var lower = fragment.toLowerCase(Locale.ROOT);
            if (lower.contains("<html") || lower.contains("<body") || lower.contains("<style")) {
                throw new IllegalStateException("章节输出包含完整 HTML 外壳（" + section.heading() + "）");
            }
            chapters.add("<section>\n" + fragment + "\n</section>");
        }

        var shell = this.promptManagement.getPrompt(Constant.Prompts.REPORT_SHELL)
                .replace("<!--REPORT_TITLE-->", HtmlUtil.escape(outline.title()))
                .replace("<!--REPORT_CONTENT-->", String.join("\n", chapters));
        log.info("[{}] 分章节报告拼接完成，共 {} 章", name(), chapters.size());
        return shell;
    }

    /**
     * 生成报告大纲：模型只返回 JSON；解析失败直接失败，不静默退化成单次长文生成。
     */
    private Outline generateOutline(String task) {
        var system = this.promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_OUTLINE_SYSTEM);
        var user = StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_OUTLINE_USER_TASK),
                Map.of(Constant.TASK, task));
        // 大纲是内部结构数据，不推送到客户端
        return parseOutline(this.solveWithPrompts(system, user, false, null));
    }

    /**
     * 解析大纲 JSON，并在逐章生成前补齐必需章节。
     * 返回结构供单测直接验证，不触发 LLM 调用。
     */
    Outline parseOutline(String raw) {
        var json = OutputParser.extractJsonObject(raw);
        if (json == null) {
            throw new IllegalStateException("报告大纲解析失败：模型未返回合法 JSON");
        }
        var title = StrUtil.blankToDefault(json.getStr("title"), "研究报告");
        var sectionsJson = json.getJSONArray("sections");
        if (sectionsJson == null || sectionsJson.isEmpty()) {
            throw new IllegalStateException("报告大纲为空");
        }
        List<OutlineSection> sections = new ArrayList<>();
        int limit = Math.max(1, this.maxSections);
        for (Object item : sectionsJson) {
            if (sections.size() >= limit) {
                break;
            }
            if (!(item instanceof JSONObject obj)) {
                continue;
            }
            var heading = obj.getStr("heading");
            if (StrUtil.isBlank(heading)) {
                continue;
            }
            sections.add(new OutlineSection(heading, StrUtil.nullToEmpty(obj.getStr("focus"))));
        }
        if (sections.isEmpty()) {
            throw new IllegalStateException("报告大纲为空");
        }
        sections = ensureRequiredSections(sections);
        return new Outline(title, List.copyOf(sections), outlineText(sections));
    }

    /**
     * 补齐必需章节：按 requiredSections 顺序把缺失章节插到语义相邻位置；
     * 契约关闭或未注入配置时原样返回。别名沿用完整性检查的匹配口径。
     */
    List<OutlineSection> ensureRequiredSections(List<OutlineSection> original) {
        if (reportProperties == null || !reportProperties.isEnabled()) {
            return original;
        }
        var required = reportProperties.getRequiredSections();
        var sections = new ArrayList<>(original);
        for (int i = 0; i < required.size(); i++) {
            var sectionName = required.get(i);
            if (StrUtil.isBlank(sectionName) || containsSection(sections, sectionName)) {
                continue;
            }
            sections.add(insertPosition(sections, required, i),
                    new OutlineSection(sectionName, ReportContract.defaultFocus(sectionName)));
            log.warn("[{}] 大纲缺少必需章节「{}」，已自动补入", name(), sectionName);
        }
        if (sections.size() > Math.max(1, this.maxSections)) {
            log.warn("[{}] 补齐必需章节后大纲为 {} 章，超过 max-sections={}",
                    name(), sections.size(), this.maxSections);
        }
        return sections;
    }

    private boolean containsSection(List<OutlineSection> sections, String required) {
        return sections.stream().anyMatch(section -> matchesHeading(section.heading(), required));
    }

    private boolean matchesHeading(String heading, String required) {
        if (StrUtil.isBlank(heading)) {
            return false;
        }
        if (heading.contains(required)) {
            return true;
        }
        for (String alias : reportProperties.getSectionAliases().getOrDefault(required, List.of())) {
            if (StrUtil.isNotBlank(alias) && heading.contains(alias)) {
                return true;
            }
        }
        return false;
    }

    private int insertPosition(List<OutlineSection> sections, List<String> required, int index) {
        if (index == 0) {
            return 0;
        }
        int previous = lastIndexOf(sections, required.get(index - 1));
        if (previous >= 0) {
            return previous + 1;
        }
        for (int i = index + 1; i < required.size(); i++) {
            int next = lastIndexOf(sections, required.get(i));
            if (next >= 0) {
                return next;
            }
        }
        return sections.size();
    }

    private int lastIndexOf(List<OutlineSection> sections, String required) {
        for (int i = sections.size() - 1; i >= 0; i--) {
            if (matchesHeading(sections.get(i).heading(), required)) {
                return i;
            }
        }
        return -1;
    }

    private static String outlineText(List<OutlineSection> sections) {
        var sb = new StringBuilder();
        for (var section : sections) {
            sb.append("- ").append(section.heading());
            if (StrUtil.isNotBlank(section.focus())) {
                sb.append("：").append(section.focus());
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    record Outline(String title, List<OutlineSection> sections, String text) {
    }

    record OutlineSection(String heading, String focus) {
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
