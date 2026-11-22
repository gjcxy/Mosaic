package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * 导入残留自动重导器（用户上传通道的重启恢复）。
 * <p>
 * 与 {@link BuiltinKnowledgeInitializer}（内置文档通道）并列：启动后扫描导入记录中
 * PENDING/FAILED 的 UPLOAD 来源残留——进程崩溃留下的 PENDING 占位、或上次导入失败的 FAILED 记录，
 * 按落盘路径（import_record.file_path，见 KnowledgeImportService 落盘）重读原始文档并重新走导入流水线
 * （流水线内 deleteByHash 清旧块 + 双写 ES，天然幂等）。
 * <p>
 * 内置文档（BUILTIN）残留由 BuiltinKnowledgeInitializer 从 classpath 扫描覆盖，此处不重复处理；
 * 落盘文件缺失（被清理）则更新记录错误信息并保留 FAILED，提示用户重新上传。
 */
@Slf4j
@Component
public class PendingImportRecoverer implements ApplicationRunner {

    private static final String FILE_MISSING_MSG = "源文件缺失，请重新上传（重导失败）";

    private final PgVectorRepository repository;
    private final KnowledgeImportService importService;

    @Resource(name = VectorStoreConfig.KNOWLEDGE_IMPORT_EXECUTOR)
    private ExecutorService importExecutor;

    public PendingImportRecoverer(PgVectorRepository repository, KnowledgeImportService importService) {
        this.repository = repository;
        this.importService = importService;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 异步扫描：不阻塞应用启动（与内置知识库导入同池排队）
        importExecutor.execute(this::recover);
    }

    private void recover() {
        if (!repository.isAvailable()) {
            log.warn("pgvector 不可用，跳过导入残留重导（下次启动自动重试）");
            return;
        }
        try {
            // 启动期残留量小，全量拉取后内存过滤（按 updated_at 倒序，最旧的先重导）
            var pending = repository.listImportRecords(null, 1000, 0).stream()
                    .filter(r -> SourceType.UPLOAD.name().equalsIgnoreCase(r.sourceType()))
                    .filter(r -> !ImportTaskStatus.SUCCESS.name().equalsIgnoreCase(r.status()))
                    .toList();
            if (pending.isEmpty()) {
                log.info("无待重导的导入残留（PENDING/FAILED 上传记录）");
                return;
            }
            log.info("发现 {} 条导入残留待重导", pending.size());
            for (var record : pending) {
                retryOne(record);
            }
        } catch (Exception e) {
            log.warn("导入残留重导扫描失败，本轮跳过（下次启动自动重试）: {}", e.getMessage());
        }
    }

    private void retryOne(PgVectorRepository.ImportRecord record) {
        try {
            var path = record.filePath();
            if (path == null || path.isBlank() || !Files.exists(Paths.get(path))) {
                log.warn("重导失败：源文件缺失 file={} hash={} path={}", record.fileName(), record.fileHash(), path);
                repository.upsertImportRecord(record.fileName(), record.fileHash(), SourceType.UPLOAD,
                        ImportTaskStatus.FAILED.name(), record.chunkCount(), FILE_MISSING_MSG, null,
                        record.metadata());
                return;
            }
            var bytes = Files.readAllBytes(Paths.get(path));
            importService.submit(record.fileName(), bytes, SourceType.UPLOAD, record.metadata());
            log.info("已重新提交导入残留: {} (hash={})", record.fileName(), record.fileHash());
        } catch (Exception e) {
            log.warn("重导失败 file={} hash={}: {}", record.fileName(), record.fileHash(), e.getMessage());
        }
    }
}
