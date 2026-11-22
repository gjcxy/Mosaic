package com.xtfcg.orchestraresearch.rag;

/**
 * 检索过滤条件：空字符串表示该维度不过滤。
 */
public record SearchFilter(String domain, String docType) {

    public SearchFilter {
        domain = domain == null ? "" : domain.trim();
        docType = docType == null ? "" : docType.trim();
    }

    public static SearchFilter none() {
        return new SearchFilter("", "");
    }

    public boolean hasDomain() {
        return !domain.isEmpty();
    }

    public boolean hasDocType() {
        return !docType.isEmpty();
    }
}
