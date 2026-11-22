package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;

import cn.hutool.crypto.digest.DigestUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * 内置知识库启动加载器（双路知识加载的内置通道）
 * <p>
 * 应用启动后异步扫描 {@code classpath:/knowledge-base/**}（仿 PromptManagement 的资源扫描方式），
 * 按 {@code metadata.yaml} 解析 domain/doc_type：命中 SUCCESS 导入记录只回填标签（不重导），
 * 新文档/内容变更/PENDING·FAILED 残留则复用 {@link KnowledgeImportService} 流水线导入。
 * 扫描与导入均在知识导入线程池执行，不阻塞应用启动；向量库不可用时整体跳过。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltinKnowledgeInitializer implements ApplicationRunner {

    private static final String KNOWLEDGE_BASE_LOCATION = "classpath:knowledge-base/**";
    private static final String METADATA_FILE = "metadata.yaml";

    private final PgVectorRepository repository;
    private final KnowledgeImportService importService;
    private final KnowledgeMetadataLoader metadataLoader;
    private final RagProperties ragProperties;

    @jakarta.annotation.Resource(name = VectorStoreConfig.KNOWLEDGE_IMPORT_EXECUTOR)
    private ExecutorService importExecutor;

    @Override
    public void run(ApplicationArguments args) {
        // 异步扫描：ApplicationRunner 在上下文就绪后触发，此处仅提交任务，不阻塞启动
        importExecutor.execute(this::scanAndImport);
    }

    private void scanAndImport() {
        if (!repository.isAvailable()) {
            log.warn("pgvector 不可用，跳过内置知识库导入（应用其他功能不受影响）");
            return;
        }
        var resolver = new PathMatchingResourcePatternResolver();
        try {
            var catalog = metadataLoader.load();
            Resource[] resources = resolver.getResources(KNOWLEDGE_BASE_LOCATION);
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                var fileName = resource.getFilename();
                if (fileName == null) {
                    continue;
                }
                // 跳过 Word 等办公软件在编辑时产生的临时锁文件（~$ 前缀），避免把垃圾内容导入知识库
                if (fileName.startsWith("~$")) {
                    log.info("跳过办公软件临时锁文件: {}", fileName);
                    continue;
                }
                if (METADATA_FILE.equals(fileName)) {
                    log.info("跳过知识库元数据文件: {}", fileName);
                    continue;
                }
                if (!isSupportedDocument(fileName)) {
                    log.info("跳过不支持的内置文件: {}", fileName);
                    continue;
                }
                var bytes = resource.getContentAsByteArray();
                var hash = DigestUtil.sha256Hex(bytes);
                var metadata = catalog.resolve(fileName);

                var record = repository.findByHash(hash);
                if (record != null && ImportTaskStatus.SUCCESS.name().equals(record.status())) {
                    importService.backfillMetadata(fileName, hash, metadata);
                    log.info("内置文档标签已回填: {} -> {}/{}", fileName,
                            metadata.domain(), metadata.docType());
                    continue;
                }
                log.info("开始导入内置文档: {}", fileName);
                importService.submit(fileName, bytes, SourceType.BUILTIN, metadata);
            }
            logDomainSummary();
        } catch (Exception e) {
            log.warn("内置知识库扫描失败，本轮跳过（下次启动自动重试）: {}", e.getMessage());
        }
    }

    private static boolean isSupportedDocument(String fileName) {
        var lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".docx") || lower.endsWith(".txt")
                || lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    private void logDomainSummary() {
        var counts = repository.countDocsByDomain();
        log.info("知识库域分布（文档数）: {}", counts);
        var domain = ragProperties.getRetrieval().getDomain();
        if (domain != null && !domain.isBlank() && counts.getOrDefault(domain, 0) == 0) {
            log.warn("生产检索域 {} 当前没有文档，请检查 metadata.yaml 或等待导入完成", domain);
        }
    }
}
