package com.xtfcg.orchestraresearch.rag.config;

import cn.hutool.core.thread.ThreadFactoryBuilder;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 向量库相关配置
 * <p>
 * 提供嵌入模型配置（embedding-model）、知识库参数（xtfcg.rag）与知识导入专用线程池。
 * 线程池采用有界队列 + CallerRunsPolicy：大文档解析任务与主业务隔离，
 * 队列满时由提交线程兜底执行，保证任务不丢失。
 */
@Configuration
public class VectorStoreConfig {

    public static final String KNOWLEDGE_IMPORT_EXECUTOR = "knowledgeImportExecutor";
    public static final String ES_WRITE_EXECUTOR = "esWriteExecutor";

    /**
     * 嵌入模型配置：OpenAI 兼容 /embeddings 端点（默认智谱 embedding-3）
     */
    @Bean
    @ConfigurationProperties(prefix = "embedding-model")
    public EmbeddingModelConfig embeddingModelConfig() {
        return new EmbeddingModelConfig();
    }

    /**
     * 知识库参数：分块/去重/线程池
     */
    @Bean
    @ConfigurationProperties(prefix = "xtfcg.rag")
    public RagProperties ragProperties() {
        return new RagProperties();
    }

    /**
     * ES 全文索引双写专用单线程投递池：与知识导入池解耦，
     * ES 不可用/慢时只排队不阻塞导入主流程；队列满由提交线程兜底（CallerRunsPolicy）
     */
    @Bean(name = ES_WRITE_EXECUTOR, destroyMethod = "shutdown")
    public ExecutorService esWriteExecutor() {
        return new ThreadPoolExecutor(
                1, 1,
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(500),
                ThreadFactoryBuilder.create().setNamePrefix("kb-es-writer-").setDaemon(true).build(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /**
     * 知识导入专用线程池：有界队列隔离大文档解析，避免阻塞主流程
     */
    @Bean(name = KNOWLEDGE_IMPORT_EXECUTOR, destroyMethod = "shutdown")
    public ExecutorService knowledgeImportExecutor(RagProperties ragProperties) {
        var pool = ragProperties.getPool();
        return new ThreadPoolExecutor(
                pool.getCore(),
                pool.getMax(),
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(pool.getQueue()),
                ThreadFactoryBuilder.create().setNamePrefix("kb-import-").setDaemon(true).build(),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /**
     * 嵌入模型配置（对应 yaml 的 embedding-model 块）
     */
    @Data
    public static class EmbeddingModelConfig {
        String baseUrl;         // OpenAI 兼容 API 基础 URL（以 / 结尾）
        String apiKey;          // API 密钥
        String modelName;       // 嵌入模型名
        int dimensions = 1024;  // 向量维度（DDL 与请求参数均使用该值，保证一致性）
        int timeoutMs = 30000;  // 请求超时
        int maxRetries = 2;     // 失败重试次数
    }
}
