package com.xtfcg.orchestraresearch.agent.prompt;

import cn.hutool.core.io.IoUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.review.ReportContract;
import com.xtfcg.orchestraresearch.constants.Constant;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
public class PromptManagement {

    @Value("${prompt.locale:/prompts}")
    private String locale;

    @jakarta.annotation.Resource
    private ReportContract reportContract;

    private static final Map<String, String> PROMPT_MAP = new ConcurrentHashMap<>();

    /**
     * 初始化操作，读取prompt目录下的所有文件，并将文件内容保存到PROMPT_MAP中，
     * 随后校验 Constant.Prompts 中声明的提示词是否全部就绪（缺失即启动失败）。
     *
     * @throws IOException 读取文件异常
     */
    @PostConstruct
    void init() throws IOException {
        // 使用 ** 递归匹配 prompts 目录下的子目录（planner/researcher/reviewer/writer 等）
        String pattern = StrUtil.format("classpath:{}/**/*.txt", this.locale);
        PathMatchingResourcePatternResolver loader = new PathMatchingResourcePatternResolver();
        Resource[] resources = loader.getResources(pattern);
        for (Resource resource : resources) {
            PROMPT_MAP.put(resource.getFilename(), IoUtil.readUtf8(resource.getInputStream()));
            log.info("加载prompt（{}）文件成功！", resource.getFilename());
        }
        validateDeclaredPrompts(PROMPT_MAP);
        log.info("提示词校验通过：已加载 {} 个文件，Constant.Prompts 声明全部就绪", PROMPT_MAP.size());
    }

    /**
     * 启动期校验：Constant.Prompts 中声明的每个提示词都必须已加载。
     * <p>
     * 缺一个就直接启动失败——否则运行期 {@link #getPrompt(String)} 拿不到内容，
     * 模型收到空提示词却不报任何错，表现为"模型突然不遵守规则"，极难定位。
     *
     * @param loaded 已加载的提示词表（key 为文件名，含 .txt 后缀）
     * @throws IllegalStateException 存在缺失的提示词
     */
    static void validateDeclaredPrompts(Map<String, String> loaded) {
        var missing = new ArrayList<String>();
        for (var field : Constant.Prompts.class.getDeclaredFields()) {
            if (!String.class.equals(field.getType())) {
                continue;
            }
            try {
                var name = (String) field.get(null);
                if (name != null && !loaded.containsKey(name + ".txt")) {
                    missing.add(name);
                }
            } catch (IllegalAccessException e) {
                // 接口常量均为 public static final，正常不会走到；不因反射问题阻断启动
                log.warn("读取提示词常量失败（已跳过校验）: {}", field.getName());
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(StrUtil.format(
                    "提示词文件缺失，请检查文件名拼写或资源是否打包：{}", missing));
        }
    }

    /**
     * 根据名称获取prompt内容。取不到时抛异常而非返回 null：空提示词会静默传给模型，
     * 比启动期失败难排查得多。
     *
     * @param name prompt名称（可带或不带 .txt 后缀）
     * @return prompt内容
     * @throws IllegalStateException 提示词不存在
     */
    public String getPrompt(String name) {
        String key = StrUtil.endWith(name, ".txt") ? name : name + ".txt";
        var prompt = PROMPT_MAP.get(key);
        if (prompt == null) {
            throw new IllegalStateException(StrUtil.format(
                    "提示词不存在: {}（已加载 {} 个文件，请检查 Constant.Prompts 中的名称与 prompts 目录下的文件名）",
                    key, PROMPT_MAP.size()));
        }
        return applyReportContract(prompt);
    }

    /**
     * 运行时注入报告硬契约：只有包含占位符的提示词才替换，其余提示词逐字返回。
     */
    private String applyReportContract(String prompt) {
        boolean fullContract = prompt.contains("{{REPORT_CONTRACT}}");
        boolean sectionContract = prompt.contains("{{REPORT_SECTION_CONTRACT}}");
        if (!fullContract && !sectionContract) {
            return prompt;
        }
        if (reportContract == null) {
            throw new IllegalStateException("提示词包含报告契约占位符，但 ReportContract 未注入");
        }
        return prompt
                .replace("{{REPORT_CONTRACT}}", reportContract.renderForPrompt())
                .replace("{{REPORT_SECTION_CONTRACT}}", reportContract.renderForSectionPrompt());
    }
}
