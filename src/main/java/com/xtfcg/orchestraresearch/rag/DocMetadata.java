package com.xtfcg.orchestraresearch.rag;

import java.util.regex.Pattern;

/**
 * 知识文档标签：domain 用于生产检索域过滤，doc_type 用于类型过滤。
 * 值为小写字符串；空值非法，调用方用默认值兜底。
 */
public record DocMetadata(String domain, String docType) {

    private static final Pattern DOMAIN_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern DOC_TYPE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    /** 未显式标注的上传文档：不进入 ai_industry 生产域 */
    public static final DocMetadata UPLOAD_DEFAULT = new DocMetadata("general", "upload");
    /** 内置文档缺失/非法元数据时的兜底：不进入生产域 */
    public static final DocMetadata BUILTIN_FALLBACK = new DocMetadata("general", "other");

    public DocMetadata {
        domain = domain == null ? "" : domain.trim();
        docType = docType == null ? "" : docType.trim();
    }

    public boolean isValid() {
        return DOMAIN_PATTERN.matcher(domain).matches() && DOC_TYPE_PATTERN.matcher(docType).matches();
    }

    /** 上传参数逐项回退默认值：domain/docType 为空时分别用 general/upload。 */
    public static DocMetadata ofOrDefault(String domain, String docType) {
        var safeDomain = domain == null || domain.isBlank() ? UPLOAD_DEFAULT.domain() : domain.trim();
        var safeDocType = docType == null || docType.isBlank() ? UPLOAD_DEFAULT.docType() : docType.trim();
        return new DocMetadata(safeDomain, safeDocType);
    }
}
