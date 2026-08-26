package com.xtfcg.orchestraresearch.rag;

/**
 * 知识来源类型：内置知识库（启动自动加载）/ 用户上传（REST 扩展）
 */
public enum SourceType {

    /** 内置知识库文档（classpath:/knowledge-base/） */
    BUILTIN,

    /** 用户上传文档 */
    UPLOAD
}
