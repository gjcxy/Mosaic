package com.xtfcg.orchestraresearch.rag.config;

import lombok.Data;

/**
 * 知识库（RAG）配置
 * <p>
 * 分块参数、语义去重阈值、嵌入批大小与导入线程池参数，
 * 统一挂载在 {@code xtfcg.rag} 前缀下，见 application.yaml。
 * <p>
 * {@code @Bean + @ConfigurationProperties} 完成，本类不再重复声明前缀（避免 Duplicated prefix）。
 */
@Data
public class RagProperties {

    /** 单块最大字符数 */
    private int chunkSize = 800;

    /** 相邻块重叠字符数 */
    private int chunkOverlap = 100;

    /** 语义去重余弦相似度阈值：块与库中已有内容相似度 >= 该值即跳过，防止数据污染 */
    private double dedupThreshold = 0.92;

    /** 每批嵌入请求的文本条数 */
    private int embeddingBatchSize = 8;

    /** 单文档分块数上限，超限判定为异常文档（防超大文件拖垮导入流程） */
    private int maxChunks = 500;

    /** 用户上传文档落盘目录（重导数据源；文件名 = {hash}.{ext}） */
    private String uploadDir = "data/knowledge-upload/";

    /** 知识导入线程池参数 */
    private Pool pool = new Pool();

    /** 混合检索（pgvector 向量 + ES 全文）融合参数 */
    private Hybrid hybrid = new Hybrid();

    /** 分块策略参数 */
    private Chunking chunking = new Chunking();

    /** 知识库检索查询改写参数 */
    private Rewrite rewrite = new Rewrite();

    /** 生产检索过滤（RagTool / Researcher 预检索使用；benchmark 端点默认不受影响） */
    private Retrieval retrieval = new Retrieval();

    @Data
    public static class Pool {
        /** 核心线程数 */
        private int core = 2;
        /** 最大线程数 */
        private int max = 4;
        /** 有界队列容量 */
        private int queue = 20;
    }

    @Data
    public static class Hybrid {
        /** RRF 融合常数 k：控制两通道名次的相对权重，越大越平均 */
        private int rrfK = 60;
        /** 每通道预取倍数：各通道取 topK × 该值再融合，去重后仍有足够候选截断回 topK */
        private int perChannelMultiplier = 2;
        /** 向量通道最低余弦相似度（SQL 侧过滤）；0.35 按当前 embedding 模型的相似度分布标定，换模型需重测 */
        private double vectorMinScore = 0.35;
        /** 融合后精排：开关关闭时行为与无 rerank 完全一致 */
        private Rerank rerank = new Rerank();
    }

    @Data
    public static class Chunking {
        /** 结构感知分块开关；关闭时保持 legacy 行为 */
        private boolean structuredEnabled = false;
        /** 生成嵌入时是否拼接标题路径 */
        private boolean headingInEmbedding = true;
    }

    @Data
    public static class Rewrite {
        /** 是否启用查询改写（关闭时不调用改写模型，行为与改动前一致） */
        private boolean enabled = false;
        /** OpenAI 兼容 chat completions 端点 */
        private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";
        /** API Key（默认取 DASH_SCOPE_API_KEY） */
        private String apiKey = "";
        /** 轻量改写模型（qwen-turbo 在本环境限流，改用 qwen-flash） */
        private String model = "qwen-flash";
        /** 请求超时 */
        private int timeoutMs = 1500;
        /** 单次改写最大输出 token */
        private int maxTokens = 200;
        /** 原 query + 改写 query 的总条数上限 */
        private int maxQueries = 3;
        /** 采样温度 */
        private double temperature = 0.2;
    }

    @Data
    public static class Retrieval {
        /** 生产检索域；空字符串=不过滤 */
        private String domain = "";
        /** 生产检索文档类型；空字符串=不按类型过滤 */
        private String docType = "";
    }

    @Data
    public static class Rerank {
        /** 是否启用精排 */
        private boolean enabled = false;
        /** 进入精排的候选数（融合后先取该数量，再截断回 topK） */
        private int topN = 20;
        /** 精排模型 */
        private String model = "gte-rerank-v2";
        /** DashScope rerank 端点 */
        private String baseUrl = "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
        /** API Key（默认取 DASH_SCOPE_API_KEY） */
        private String apiKey = "";
        /** 请求超时 */
        private int timeoutMs = 3000;
        /** 单条候选送入精排的最大字符数 */
        private int maxDocChars = 1200;
    }
}
