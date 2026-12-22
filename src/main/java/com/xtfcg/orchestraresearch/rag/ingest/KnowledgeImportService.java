package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.store.EsDocumentStore;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.document.TextChunker;
import com.xtfcg.orchestraresearch.rag.document.DocumentLoader;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;

import cn.hutool.core.collection.ListUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 知识导入编排服务
 * <p>
 * 统一流水线：SHA-256 指纹 → 导入记录检查（快速路径）→ 解析 → 分块 → 批量嵌入 →
 * 语义去重 → 入库 → 写导入记录。内置知识库与用户上传共用此流水线（双路知识加载）。
 * <p>
 * 去重双保险：
 * <ul>
 *   <li><b>文件指纹去重</b>：SHA-256 命中 SUCCESS 记录直接跳过（零解析成本）；</li>
 *   <li><b>语义去重</b>：每块嵌入后对「其他文件」做 top-1 余弦检索，相似度 ≥ 阈值跳过该块。</li>
 * </ul>
 * 任务异步执行于专用有界线程池 {@code knowledgeImportExecutor}（大文档解析与主业务隔离）。
 */
@Slf4j
@Service
public class KnowledgeImportService {

    /** 内存注册表完成任务数超过该值时淘汰最旧完成项，防无限增长 */
    private static final int TASK_REGISTRY_CAP = 2000;

    private final PgVectorRepository repository;
    private final EsDocumentStore esDocumentStore;
    private final DocumentLoader documentLoader;
    private final TextChunker textChunker;
    private final EmbeddingService embeddingService;
    private final RagProperties ragProperties;

    @Resource(name = VectorStoreConfig.KNOWLEDGE_IMPORT_EXECUTOR)
    private ExecutorService importExecutor;

    /** ES 全文索引专用单线程投递池（与知识导入池解耦，双写失败不阻塞导入） */
    @Resource(name = VectorStoreConfig.ES_WRITE_EXECUTOR)
    private ExecutorService esWriteExecutor;

    @Resource
    private CacheService cacheService;
    @Resource
    private CacheKeys cacheKeys;

    /** taskId -> 任务 */
    private final Map<String, ImportTask> tasks = new ConcurrentHashMap<>();
    /** fileHash -> taskId，内存级并发去重（同一文件同时只产生一个导入任务） */
    private final Map<String, String> inFlightHashes = new ConcurrentHashMap<>();

    public KnowledgeImportService(PgVectorRepository repository,
                                  EsDocumentStore esDocumentStore,
                                  DocumentLoader documentLoader,
                                  TextChunker textChunker,
                                  EmbeddingService embeddingService,
                                  RagProperties ragProperties) {
        this.repository = repository;
        this.esDocumentStore = esDocumentStore;
        this.documentLoader = documentLoader;
        this.textChunker = textChunker;
        this.embeddingService = embeddingService;
        this.ragProperties = ragProperties;
    }

    /**
     * 提交导入任务（异步）。
     * <p>
     * 快速路径：同 hash 已有导入中任务 → 返回同任务；已有 SUCCESS 记录 → 返回 duplicate=true（不解析）。
     * 否则登记任务、落 PENDING 占位记录（进程崩溃后重启可安全重导）、提交线程池。
     *
     * @return 任务快照（duplicate=true 表示文件指纹去重命中，无需导入）
     */
    public ImportTaskResult submit(String fileName, byte[] bytes, SourceType sourceType) {
        return submit(fileName, bytes, sourceType,
                sourceType == SourceType.UPLOAD
                        ? DocMetadata.UPLOAD_DEFAULT
                        : DocMetadata.BUILTIN_FALLBACK);
    }

    public synchronized ImportTaskResult submit(String fileName, byte[] bytes, SourceType sourceType,
                                                DocMetadata metadata) {
        var hash = DigestUtil.sha256Hex(bytes);

        // 1. 内存级并发去重：同一文件已有导入中任务
        var inflightTaskId = inFlightHashes.get(hash);
        if (inflightTaskId != null) {
            var running = tasks.get(inflightTaskId);
            if (running != null) {
                log.info("文件正在导入中，复用任务: {} (taskId={})", fileName, inflightTaskId);
                return running.snapshot();
            }
        }

        // 2. 文件指纹去重：历史已成功导入 → 零成本跳过
        var record = repository.findByHash(hash);
        if (record != null && ImportTaskStatus.SUCCESS.name().equals(record.status())) {
            log.info("文件指纹命中已导入记录，跳过: {} (hash={})", fileName, hash);
            return new ImportTaskResult(null, fileName, hash, sourceType, ImportTaskStatus.SUCCESS,
                    record.chunkCount(), record.chunkCount(), 0, null, 0, true);
        }
        // 非 SUCCESS（PENDING/FAILED 残留）→ 走重导入，safeRun 中先清旧块保证幂等

        // 3. 登记任务 + 落盘 + 占位记录 + 异步执行
        var task = new ImportTask(fileName, hash, sourceType, metadata);
        if (sourceType == SourceType.UPLOAD) {
            // 上传文档落盘：重启后 FAILED/PENDING 残留可据此自动重导（见 PendingImportRecoverer）
            task.setFilePath(persistUploadFile(fileName, bytes, hash));
        }
        tasks.put(task.getTaskId(), task);
        inFlightHashes.put(hash, task.getTaskId());
        try {
            repository.upsertImportRecord(fileName, hash, sourceType, ImportTaskStatus.PENDING.name(), 0, null,
                    task.getFilePath(), task.getMetadata());
        } catch (Exception e) {
            // 占位失败不阻断提交（如 DB 瞬时不可用），safeRun 会再次落库并最终标记 FAILED
            log.warn("导入占位记录写入失败: {}", e.getMessage());
        }
        importExecutor.execute(() -> safeRun(task, bytes));
        evictFinishedIfNeeded();
        log.info("知识导入任务已提交: {} (taskId={}, source={})", fileName, task.getTaskId(), sourceType);
        return task.snapshot();
    }

    /**
     * 查询任务状态（REST 轮询用）。
     *
     * @return 任务快照，未知任务返回 null
     */
    public ImportTaskResult getTask(String taskId) {
        var task = tasks.get(taskId);
        return task == null ? null : task.snapshot();
    }

    /**
     * 池内线程执行体：完整导入流水线，异常一律转为 FAILED 状态并落库（下次启动可自动重试）。
     */
    private void safeRun(ImportTask task, byte[] bytes) {
        task.setStatus(ImportTaskStatus.RUNNING);
        var start = System.currentTimeMillis();
        try {
            if (!repository.isAvailable()) {
                throw new ImportException("pgvector 向量库不可用（检查 PostgreSQL 服务与 vector 扩展）");
            }

            // 1. 解析 → 分块
            var doc = documentLoader.load(bytes, task.getFileName());
            var chunks = textChunker.chunk(doc.content());
            if (chunks.isEmpty()) {
                throw new ImportException("文档解析后内容为空");
            }
            if (chunks.size() > ragProperties.getMaxChunks()) {
                throw new ImportException(StrUtil.format("分块数 {} 超过上限 {}，文档疑似异常",
                        chunks.size(), ragProperties.getMaxChunks()));
            }
            task.getTotalChunks().set(chunks.size());

            // 2. 幂等：清理该指纹旧块（FAILED/PENDING 重导场景）
            repository.deleteByHash(task.getFileHash());

            // 3. 分批嵌入 + 逐块语义去重（排除同文件，避免重叠分块自误伤）
            var accepted = new ArrayList<PgVectorRepository.ChunkWithVector>();
            var texts = chunks.stream().map(this::embeddingText).toList();
            int offset = 0;
            for (List<String> batch : ListUtil.partition(texts, Math.max(1, ragProperties.getEmbeddingBatchSize()))) {
                List<float[]> vectors = embeddingService.embed(batch);
                for (int i = 0; i < batch.size(); i++) {
                    var chunk = chunks.get(offset + i);
                    double maxScore = repository.maxSimilarity(vectors.get(i), task.getFileHash());
                    if (maxScore >= ragProperties.getDedupThreshold()) {
                        task.getDedupedChunks().incrementAndGet();
                    } else {
                        accepted.add(new PgVectorRepository.ChunkWithVector(
                                chunk.index(), chunk.text(), chunk.heading(), vectors.get(i)));
                        task.getImportedChunks().incrementAndGet();
                    }
                }
                offset += batch.size();
            }

            // 4. 入库 + 成功记录
            if (!accepted.isEmpty()) {
                repository.insertChunks(task.getFileName(), task.getSourceType(), task.getFileHash(),
                        accepted, task.getMetadata());
            }
            repository.upsertImportRecord(task.getFileName(), task.getFileHash(), task.getSourceType(),
                    ImportTaskStatus.SUCCESS.name(), accepted.size(), null, task.getFilePath(),
                    task.getMetadata());

            // 5. 同步 ES 全文索引（异步、独立线程池：先按指纹清旧块，再写本次分块）
            esWriteExecutor.execute(() -> syncToEs(task, accepted));

            task.setStatus(ImportTaskStatus.SUCCESS);
            bumpKbVersion("import-success:" + task.getFileHash());
            log.info("知识导入成功 file={} total={} imported={} deduped={} elapsed={}ms",
                    task.getFileName(), chunks.size(), accepted.size(),
                    task.getDedupedChunks().get(), System.currentTimeMillis() - start);
        } catch (Exception e) {
            task.setErrorMsg(StrUtil.truncateUtf8(e.getMessage(), 2000));
            task.setStatus(ImportTaskStatus.FAILED);
            try {
                repository.upsertImportRecord(task.getFileName(), task.getFileHash(), task.getSourceType(),
                        ImportTaskStatus.FAILED.name(), 0, StrUtil.truncateUtf8(e.getMessage(), 2000),
                        task.getFilePath(), task.getMetadata());
            } catch (Exception recordEx) {
                log.warn("导入失败记录落库失败: {}", recordEx.getMessage());
            }
            log.error("知识导入失败 file={} hash={}: {}", task.getFileName(), task.getFileHash(), e.getMessage());
        } finally {
            task.setFinishedAt(System.currentTimeMillis());
            inFlightHashes.remove(task.getFileHash());
        }
    }

    /** 嵌入文本：标题路径拼在正文前；关闭开关或标题为空时保持原文。 */
    private String embeddingText(TextChunker.TextChunk chunk) {
        var heading = StrUtil.nullToEmpty(chunk.heading()).strip();
        if (!ragProperties.getChunking().isHeadingInEmbedding() || heading.isEmpty()) {
            return chunk.text();
        }
        return heading + "\n" + chunk.text();
    }

    /**
     * 上传文档落盘：{uploadDir}/{hash}.{ext}（hash 命名幂等，同文件重复上传不重复写盘）。
     * 落盘失败仅告警不阻断导入（本次导入正常，只是失去重启重导能力）。
     *
     * @return 落盘绝对路径，失败返回 null
     */
    private String persistUploadFile(String fileName, byte[] bytes, String hash) {
        try {
            var dir = java.nio.file.Paths.get(ragProperties.getUploadDir());
            java.nio.file.Files.createDirectories(dir);
            var ext = StrUtil.subAfter(fileName, '.', true);
            var target = dir.resolve(hash + (StrUtil.isEmpty(ext) ? "" : "." + ext));
            if (!java.nio.file.Files.exists(target)) {
                java.nio.file.Files.write(target, bytes);
            }
            return target.toString();
        } catch (Exception e) {
            log.warn("上传文档落盘失败（本次导入不受影响，但重启后无法自动重导）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 导入记录分页查询（管理端点）：DB 历史记录 + 内存运行态合并。
     * 内存中 RUNNING/PENDING 的任务以实时状态覆盖 DB 残留占位（chunk 计数为准）。
     *
     * @param status 状态过滤（SUCCESS/PENDING/FAILED，大小写不敏感），null 查全部
     */
    public List<PgVectorRepository.ImportRecord> listImportRecords(String status, int limit, int offset) {
        var records = repository.listImportRecords(status, limit, offset);
        if (records.isEmpty()) {
            return records;
        }
        var merged = new ArrayList<PgVectorRepository.ImportRecord>(records.size());
        for (var record : records) {
            var live = runningByHash(record.fileHash());
            if (live != null && live.status() != ImportTaskStatus.SUCCESS) {
                // 内存运行态覆盖 DB 残留状态（RUNNING 计数实时刷新）
                merged.add(new PgVectorRepository.ImportRecord(
                        record.fileName(), record.fileHash(), record.sourceType(),
                        live.status().name(),
                        live.importedChunks(), record.errorMsg(), record.filePath(),
                        record.domain(), record.docType()));
            } else {
                merged.add(record);
            }
        }
        return merged;
    }

    /**
     * 按 fileHash 重导上传文档（管理端点）。
     * 已导入成功拒绝重导；落盘源文件缺失返回失败提示。BUILTIN 来源无落盘文件，
     * 重导由启动扫描（BuiltinKnowledgeInitializer）覆盖，此处同样返回缺失提示。
     *
     * @return null = 记录不存在；duplicate=true = 已导入成功（拒绝重导）；否则新导入任务快照
     */
    public ImportTaskResult retryUpload(String fileHash) {
        var record = repository.findByHash(fileHash);
        if (record == null) {
            return null;
        }
        if (ImportTaskStatus.SUCCESS.name().equalsIgnoreCase(record.status())) {
            return new ImportTaskResult(null, record.fileName(), fileHash, SourceType.UPLOAD,
                    ImportTaskStatus.SUCCESS, record.chunkCount(), record.chunkCount(), 0,
                    "该文件已导入成功，无需重导", 0, true);
        }
        var path = record.filePath();
        if (path == null || path.isBlank() || !Files.exists(Paths.get(path))) {
            return new ImportTaskResult(null, record.fileName(), fileHash, SourceType.UPLOAD,
                    ImportTaskStatus.FAILED, 0, 0, 0, "源文件缺失，无法重导，请重新上传", 0, false);
        }
        try {
            return submit(record.fileName(), Files.readAllBytes(Paths.get(path)),
                    SourceType.UPLOAD, record.metadata());
        } catch (Exception e) {
            log.warn("重导失败 file={} hash={}: {}", record.fileName(), fileHash, e.getMessage());
            return new ImportTaskResult(null, record.fileName(), fileHash, SourceType.UPLOAD,
                    ImportTaskStatus.FAILED, 0, 0, 0, "重导失败: " + e.getMessage(), 0, false);
        }
    }

    /**
     * 内存注册表按 fileHash 查运行中任务（管理列表合并实时状态用）。
     */
    private ImportTaskResult runningByHash(String fileHash) {
        var taskId = inFlightHashes.get(fileHash);
        var task = taskId == null ? null : tasks.get(taskId);
        return task != null ? task.snapshot() : null;
    }

    /**
     * 启动回填：只改标签，不重导、不重新嵌入。ES 失败仅告警，下次启动重试。
     */
    public void backfillMetadata(String fileName, String fileHash, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        repository.updateMetadata(fileHash, meta);
        try {
            esDocumentStore.updateMetadata(fileHash, meta);
        } catch (Exception e) {
            log.warn("ES 标签回填失败（pgvector 已更新，下次启动重试）file={} hash={}: {}",
                    fileName, fileHash, e.getMessage());
        }
        bumpKbVersion("backfill:" + fileHash);
    }

    /**
     * ES 全文索引同步（在 esWriteExecutor 单线程中执行）：按指纹清旧块 → 写本次分块。
     * <p>
     * 两步必须在同一任务内、按此顺序执行：pgvector 侧 {@code deleteByHash} 是全清后重插，
     * 而 ES 侧幂等键（_id = hash_块序号）只覆盖"本次写入的块"——重导接受的块变少时
     * 未被重写的旧块会永久残留，全文通道继续返回 pgvector 里已不存在的内容。
     * 最坏情形是本次全部判重、一个块都不写：pgvector 已清空而 ES 完整保留。
     * <p>
     * 写入内容与 pgvector 一致（同一批语义去重后的分块）；任何异常只告警——检索侧
     * EsRagSearchService 自身有降级，ES 不可用不影响导入结果。若清理失败则跳过写入：
     * 宁可本次不写（旧数据完整、日志可见），也不制造"新旧并存"的静默不一致。
     */
    private void syncToEs(ImportTask task, List<PgVectorRepository.ChunkWithVector> accepted) {
        try {
            esDocumentStore.deleteByFileHash(task.getFileHash());
            esDocumentStore.saveChunks(task.getFileName(), task.getSourceType(), task.getFileHash(),
                    accepted, task.getMetadata());
        } catch (Exception e) {
            log.warn("ES 全文索引同步失败（不影响导入结果）file={} hash={}: {}",
                    task.getFileName(), task.getFileHash(), e.getMessage());
        } finally {
            bumpKbVersion("es-sync:" + task.getFileHash());
        }
    }

    /** 知识库内容或标签变化后递增缓存版本号；缓存关闭或失败静默跳过 */
    private void bumpKbVersion(String reason) {
        if (cacheService == null || cacheKeys == null || !cacheService.isEnabled()) {
            return;
        }
        var version = cacheService.increment(cacheKeys.kbVersionKey());
        if (version != null) {
            log.info("知识库缓存版本递增 reason={} version={}", reason, version);
        }
    }

    /**
     * 注册表容量保护：完成任务过多时淘汰最旧完成项
     */
    private void evictFinishedIfNeeded() {
        if (tasks.size() <= TASK_REGISTRY_CAP) {
            return;
        }
        var finished = tasks.values().stream()
                .filter(t -> t.getStatus() == ImportTaskStatus.SUCCESS || t.getStatus() == ImportTaskStatus.FAILED)
                .sorted(Comparator.comparingLong(ImportTask::getFinishedAt))
                .toList();
        for (var task : finished) {
            if (tasks.size() <= TASK_REGISTRY_CAP) {
                break;
            }
            tasks.remove(task.getTaskId());
        }
    }
}
