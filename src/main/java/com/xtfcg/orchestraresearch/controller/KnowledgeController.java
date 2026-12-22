package com.xtfcg.orchestraresearch.controller;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.cache.CacheBypass;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskResult;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskStatus;
import com.xtfcg.orchestraresearch.rag.ingest.KnowledgeImportService;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.rag.retrieval.HybridRetriever;
import com.xtfcg.orchestraresearch.rag.retrieval.EsRagSearchService;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 知识库扩展 REST API（双路知识加载的用户上传通道）
 * <p>
 * 上传处理异步化：接口只做指纹快速检查与任务登记，解析/嵌入等重活
 * 在专用线程池 knowledgeImportExecutor 中执行，不阻塞 HTTP 主流程。
 */
@Slf4j
@RestController
@RequestMapping("/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeImportService knowledgeImportService;
    private final RagSearchService ragSearchService;
    private final HybridRetriever hybridRetriever;
    private final PgVectorRepository pgVectorRepository;
    private final EsRagSearchService esRagSearchService;
    private final EmbeddingService embeddingService;
    private final RagProperties ragProperties;

    /**
     * 上传知识文档（docx/txt/md，≤20MB，见 yaml multipart 配置）。
     * <ul>
     *   <li>文件指纹（SHA-256）命中历史成功导入 → 200 + duplicate=true（零解析成本）；</li>
     *   <li>否则登记异步任务 → 202 + taskId，用状态接口轮询进度。</li>
     * </ul>
     */
    @PostMapping("/upload")
    public ResponseEntity<ImportTaskResult> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "domain", required = false) String domain,
            @RequestParam(value = "docType", required = false) String docType) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        var metadata = DocMetadata.ofOrDefault(domain, docType);
        if (!metadata.isValid()) {
            log.warn("上传文档标签非法: domain={} docType={}", domain, docType);
            return ResponseEntity.badRequest().build();
        }
        var fileName = StrUtil.nullToDefault(file.getOriginalFilename(), "unnamed");
        try {
            var result = knowledgeImportService.submit(fileName, file.getBytes(),
                    SourceType.UPLOAD, metadata);
            return result.duplicate() ? ResponseEntity.ok(result) : ResponseEntity.accepted().body(result);
        } catch (Exception e) {
            log.error("上传知识文档处理失败: {}", fileName, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * 查询导入任务状态（上传接口 202 返回的 taskId 轮询用）。
     */
    @GetMapping("/import/status/{taskId}")
    public ResponseEntity<ImportTaskResult> status(@PathVariable String taskId) {
        var result = knowledgeImportService.getTask(taskId);
        return result == null
                ? ResponseEntity.notFound().build()
                : ResponseEntity.ok(result);
    }

    /**
     * 知识库检索（混合检索：pgvector 向量 + ES 全文 RRF 融合）。
     * 只读调试/验证端点；研究员智能体实际走 {@code RagTool} 同一检索链路。
     */
    @GetMapping("/search")
    public List<String> search(@RequestParam("q") String query,
                               @RequestParam(value = "topK", defaultValue = "3") int topK) {
        return ragSearchService.search(query, topK);
    }

    /**
     * 检索评测端点（benchmark/benchmark_questions.json 配套）：按策略返回带来源文件指纹的命中。
     * 仅评测用途：strategy=hybrid|vector|es 分别走 RRF 融合 / 纯向量 / 纯全文通道。
     */
    @GetMapping("/benchmark")
    public List<BenchmarkHit> benchmark(@RequestParam("q") String query,
                                        @RequestParam("strategy") String strategy,
                                        @RequestParam(value = "topK", defaultValue = "3") int topK,
                                        @RequestParam(value = "domain", required = false) String domain,
                                        @RequestParam(value = "docType", required = false) String docType) {
        try (var ignored = CacheBypass.open()) {
            var top = Math.min(Math.max(topK, 1), 20);
            var filter = new SearchFilter(domain, docType);
            if ("vector".equalsIgnoreCase(strategy)) {
                var hits = pgVectorRepository.isAvailable()
                        ? pgVectorRepository.searchSimilar(embeddingService.embed(List.of(query)).get(0), top,
                                ragProperties.getHybrid().getVectorMinScore(), filter)
                        : List.<PgVectorRepository.VectorHit>of();
                return hits.stream().map(h -> new BenchmarkHit(h.fileHash(), h.sourceName(), h.heading(),
                        h.text(), h.score(), HybridRetriever.chunkKey(h.fileHash(), h.chunkIndex()))).toList();
            }
            if ("es".equalsIgnoreCase(strategy)) {
                return esRagSearchService.searchHits(query, top, filter).stream()
                        .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                                HybridRetriever.chunkKey(h.fileHash(), h.chunkIndex()))).toList();
            }
            if ("rewrite".equalsIgnoreCase(strategy)) {
                // 评测专用：强制走改写（不受生产开关影响）
                return hybridRetriever.retrieveWithRewrite(query, top, filter, true).stream()
                        .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                                h.chunkKey())).toList();
            }
            return hybridRetriever.retrieve(query, top, filter).stream()
                    .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                            h.chunkKey())).toList();
        }
    }

    /**
     * 评测命中：来源文件指纹 + 标题 + 内容 + 通道得分 + 块级标识
     */
    public record BenchmarkHit(String fileHash, String title, String heading,
                               String content, double score, String chunkKey) {
    }

    /**
     * 导入记录列表（管理端点）：DB 历史 + 内存运行态合并。
     *
     * @param status 状态过滤（SUCCESS/PENDING/FAILED，大小写不敏感），空查全部
     * @param page   页码（从 1 起）
     * @param size   每页条数（1~100）
     */
    @GetMapping("/imports")
    public List<PgVectorRepository.ImportRecord> imports(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        var safeSize = Math.min(Math.max(size, 1), 100);
        var offset = (Math.max(page, 1) - 1) * safeSize;
        return knowledgeImportService.listImportRecords(status, safeSize, offset);
    }

    /**
     * 按文件指纹重导（管理端点）：从落盘源文件重新走导入流水线。
     * 已导入成功返回 409；源文件缺失返回 400；正常返回 202 + 新任务。
     */
    @PostMapping("/imports/retry/{fileHash}")
    public ResponseEntity<ImportTaskResult> retry(@PathVariable String fileHash) {
        var result = knowledgeImportService.retryUpload(fileHash);
        if (result == null) {
            return ResponseEntity.notFound().build();
        }
        if (result.duplicate()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(result);
        }
        return ImportTaskStatus.FAILED == result.status()
                ? ResponseEntity.badRequest().body(result)
                : ResponseEntity.accepted().body(result);
    }
}
