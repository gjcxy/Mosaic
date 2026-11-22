package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingException;
import com.xtfcg.orchestraresearch.rag.document.UnsupportedDocumentException;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.document.TextChunker;
import com.xtfcg.orchestraresearch.rag.document.DocumentLoader;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.store.EsDocumentStore;

import cn.hutool.crypto.digest.DigestUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * KnowledgeImportService 单元测试（mock 全部依赖，不依赖 DB/网络）：
 * 指纹快速路径、状态机流转、解析/嵌入异常 → FAILED、语义去重计数、并发同 hash 单任务
 */
class KnowledgeImportServiceTest {

    private PgVectorRepository repository;
    private EsDocumentStore esDocumentStore;
    private DocumentLoader documentLoader;
    private TextChunker textChunker;
    private EmbeddingService embeddingService;
    private RagProperties ragProperties;
    private KnowledgeImportService service;

    @TempDir
    private Path tempDir;

    private static final byte[] BYTES = "测试文档内容".getBytes(StandardCharsets.UTF_8);
    private static final String HASH = DigestUtil.sha256Hex(BYTES);

    @BeforeEach
    void setUp() {
        repository = mock(PgVectorRepository.class);
        esDocumentStore = mock(EsDocumentStore.class);
        documentLoader = mock(DocumentLoader.class);
        textChunker = mock(TextChunker.class);
        embeddingService = mock(EmbeddingService.class);
        ragProperties = new RagProperties();
        ragProperties.setUploadDir(tempDir.toString() + java.io.File.separator);
        service = new KnowledgeImportService(repository, esDocumentStore, documentLoader, textChunker, embeddingService, ragProperties);
        // 默认同步执行器：execute 直接跑，便于断言最终状态
        injectExecutor(r -> r.run());
        when(repository.isAvailable()).thenReturn(true);
        when(repository.findByHash(anyString())).thenReturn(null);
    }

    @Test
    void duplicateHashSkipsPipelineWithoutParsing() {
        when(repository.findByHash(HASH)).thenReturn(
                new PgVectorRepository.ImportRecord("a.docx", HASH, "upload", "SUCCESS", 5, null, null));

        var result = service.submit("a.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.duplicate()).isTrue();
        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.importedChunks()).isEqualTo(5);
        // 快速路径：零解析、零嵌入、零入库
        verify(documentLoader, never()).load(any(), anyString());
        verify(embeddingService, never()).embed(anyList());
        verify(repository, never()).insertChunks(anyString(), any(), anyString(), anyList(), any());
    }

    @Test
    void embeddingTextIncludesHeadingWhenEnabled() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0", "## 节")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        service.submit("a.docx", BYTES, SourceType.UPLOAD);

        @SuppressWarnings("unchecked")
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(embeddingService).embed(captor.capture());
        assertThat(captor.getValue()).containsExactly("## 节\n块0");
    }

    @Test
    void embeddingTextSkipsHeadingWhenDisabled() {
        ragProperties.getChunking().setHeadingInEmbedding(false);
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0", "## 节")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        service.submit("a.docx", BYTES, SourceType.UPLOAD);

        @SuppressWarnings("unchecked")
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(embeddingService).embed(captor.capture());
        assertThat(captor.getValue()).containsExactly("块0");
    }

    @Test
    void newFileRunsFullPipelineToSuccess() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0"), new TextChunker.TextChunk(1, "块1")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}, new float[]{0.2f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1); // 低于阈值 0.92，全部入库

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.errorMsg()).isNull();
        assertThat(result.totalChunks()).isEqualTo(2);
        assertThat(result.importedChunks()).isEqualTo(2);
        assertThat(result.dedupedChunks()).isZero();
        // 幂等清旧块 → 嵌入 → 入库 → 成功记录
        verify(repository).deleteByHash(HASH);
        verify(repository).insertChunks(eq("new.docx"), eq(SourceType.UPLOAD), eq(HASH), anyList(), any());
        verify(repository).upsertImportRecord(eq("new.docx"), eq(HASH), eq(SourceType.UPLOAD),
                eq(ImportTaskStatus.SUCCESS.name()), eq(2), isNull(), any(), any());
    }

    @Test
    void semanticDedupSkipsSimilarChunks() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0"), new TextChunker.TextChunk(1, "块1")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}, new float[]{0.2f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.95); // 高于阈值，全部判重

        var result = service.submit("copy.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.importedChunks()).isZero();
        assertThat(result.dedupedChunks()).isEqualTo(2);
        // 全部判重时不再执行入库，但仍写成功记录（chunkCount=0）
        verify(repository, never()).insertChunks(anyString(), any(), anyString(), anyList(), any());
        verify(repository).upsertImportRecord(eq("copy.docx"), eq(HASH), eq(SourceType.UPLOAD),
                eq(ImportTaskStatus.SUCCESS.name()), eq(0), isNull(), any(), any());
    }

    @Test
    void parseFailureMarksFailedWithErrorRecord() {
        when(documentLoader.load(any(), anyString()))
                .thenThrow(new UnsupportedDocumentException("不支持的文件格式：a.bin"));

        var result = service.submit("a.bin", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.FAILED);
        assertThat(result.errorMsg()).contains("不支持的文件格式");
        verify(repository).upsertImportRecord(eq("a.bin"), eq(HASH), eq(SourceType.UPLOAD),
                eq(ImportTaskStatus.FAILED.name()), eq(0), anyString(), any(), any());
    }

    @Test
    void embeddingFailureMarksFailed() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenThrow(new EmbeddingException("嵌入 API 返回 HTTP 401"));

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.FAILED);
        assertThat(result.errorMsg()).contains("HTTP 401");
    }

    @Test
    void unavailableVectorStoreFailsFastWithoutParsing() {
        when(repository.isAvailable()).thenReturn(false);

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.FAILED);
        assertThat(result.errorMsg()).contains("不可用");
        verify(documentLoader, never()).load(any(), anyString());
    }

    @Test
    void sameHashWhileRunningReusesExistingTask() {
        // 入队但不立即执行的 executor：两次 submit 都发生在任务运行前，模拟并发提交
        var pending = new ArrayList<Runnable>();
        injectExecutor(pending::add);

        var first = service.submit("a.docx", BYTES, SourceType.UPLOAD);
        var second = service.submit("a.docx", BYTES, SourceType.UPLOAD);

        assertThat(first.taskId()).isEqualTo(second.taskId());
        assertThat(first.status()).isEqualTo(ImportTaskStatus.PENDING);

        // 执行排队的任务后，任务正常收敛
        pending.forEach(Runnable::run);
        var finished = service.getTask(first.taskId());
        assertThat(finished.status()).isIn(ImportTaskStatus.SUCCESS, ImportTaskStatus.FAILED);
    }

    @Test
    void unknownTaskReturnsNull() {
        assertThat(service.getTask("not-exist")).isNull();
    }

    @Test
    void successfulImportWritesChunksToEs() throws Exception {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0"), new TextChunker.TextChunk(1, "块1")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}, new float[]{0.2f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        // 双写 ES：同一批语义去重后的分块（内容与入库一致）
        verify(esDocumentStore).saveChunks(eq("new.docx"), eq(SourceType.UPLOAD), eq(HASH), anyList(), any());
    }

    @Test
    void reimportClearsStaleEsChunksBeforeWriting() throws Exception {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        // _id 幂等覆盖只覆盖"本次写入的块"，必须先按指纹清旧、再写新（顺序颠倒会把新块清掉）
        var inOrder = inOrder(esDocumentStore);
        inOrder.verify(esDocumentStore).deleteByFileHash(HASH);
        inOrder.verify(esDocumentStore).saveChunks(eq("new.docx"), eq(SourceType.UPLOAD), eq(HASH), anyList(), any());
    }

    @Test
    void reimportClearsStaleEsChunksEvenWhenAllChunksDeduped() throws Exception {
        // 全部判重 → 本次无可写入的块。这正是旧实现最坏的情形：
        // pgvector 被 deleteByHash 清空，而 ES 一个字节没动，全文通道继续返回已不存在的内容
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(
                new TextChunker.TextChunk(0, "块0"), new TextChunker.TextChunk(1, "块1")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}, new float[]{0.2f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.95);

        var result = service.submit("copy.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.importedChunks()).isZero();
        verify(esDocumentStore).deleteByFileHash(HASH);
    }

    @Test
    void uploadPersistsFileForRestartRecovery() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        // 落盘文件 {hash}.{ext} 存在：重启后 PendingImportRecoverer 的重导数据源
        assertThat(Paths.get(tempDir.toString(), HASH + ".docx")).exists();
    }

    @Test
    void duplicateUploadDoesNotPersistFile() {
        when(repository.findByHash(HASH)).thenReturn(
                new PgVectorRepository.ImportRecord("a.docx", HASH, "upload", "SUCCESS", 5, null, null));

        var result = service.submit("a.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.duplicate()).isTrue();
        // 快速路径零解析零落盘
        assertThat(tempDir.toFile().listFiles()).isEmpty();
    }

    @Test
    void persistFailureDoesNotBlockImport() throws Exception {
        // uploadDir 指向已存在的普通文件：createDirectories 必失败，验证降级（仅失去重导能力）
        var blocking = tempDir.resolve("blocked");
        Files.writeString(blocking, "not a dir");
        ragProperties.setUploadDir(blocking.toString());
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.errorMsg()).isNull();
    }

    @Test
    void esWriteFailureDoesNotAffectImportResult() throws Exception {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);
        // ES 双写失败：仅告警，导入结果保持 SUCCESS，不影响 pgvector 数据
        doThrow(new java.io.IOException("es down"))
                .when(esDocumentStore).saveChunks(anyString(), any(), anyString(), anyList(), any());

        var result = service.submit("new.docx", BYTES, SourceType.UPLOAD);

        assertThat(result.status()).isEqualTo(ImportTaskStatus.SUCCESS);
        assertThat(result.errorMsg()).isNull();
        verify(repository).upsertImportRecord(eq("new.docx"), eq(HASH), eq(SourceType.UPLOAD),
                eq(ImportTaskStatus.SUCCESS.name()), eq(1), isNull(), any(), any());
    }

    @Test
    void submitWithMetadataWritesTagsThroughPipeline() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        service.submit("a.md", BYTES, SourceType.BUILTIN,
                new DocMetadata("ai_industry", "report"));

        verify(repository).insertChunks(eq("a.md"), eq(SourceType.BUILTIN), eq(HASH), anyList(),
                eq(new DocMetadata("ai_industry", "report")));
        verify(repository).upsertImportRecord(eq("a.md"), eq(HASH), eq(SourceType.BUILTIN),
                eq(ImportTaskStatus.SUCCESS.name()), eq(1), isNull(), any(),
                eq(new DocMetadata("ai_industry", "report")));
    }

    @Test
    void backfillUpdatesPgAndEs() throws Exception {
        service.backfillMetadata("a.md", HASH, new DocMetadata("ai_industry", "report"));

        verify(repository).updateMetadata(HASH, new DocMetadata("ai_industry", "report"));
        verify(esDocumentStore).updateMetadata(HASH, new DocMetadata("ai_industry", "report"));
    }

    @Test
    void backfillSwallowsEsFailure() throws Exception {
        doThrow(new java.io.IOException("es down")).when(esDocumentStore)
                .updateMetadata(anyString(), any());

        service.backfillMetadata("a.md", HASH, new DocMetadata("ai_industry", "report"));

        verify(repository).updateMetadata(eq(HASH), any());
    }

    /**
     * 用反射注入 importExecutor 与 esWriteExecutor（@Resource 字段注入，构造注入的依赖已在 setUp 中 mock）
     */
    private void injectExecutor(java.util.function.Consumer<Runnable> runner) {
        var executor = mock(ExecutorService.class);
        doAnswer(inv -> {
            runner.accept(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));
        ReflectionTestUtils.setField(service, "importExecutor", executor);
        ReflectionTestUtils.setField(service, "esWriteExecutor", executor);
    }
}
