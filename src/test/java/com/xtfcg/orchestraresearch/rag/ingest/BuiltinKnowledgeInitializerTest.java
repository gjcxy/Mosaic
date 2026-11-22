package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * BuiltinKnowledgeInitializer 单元测试：
 * SUCCESS 记录走标签回填 / 新文档带标签导入 / 向量库不可用整体跳过。
 * 扫描使用真实 classpath（knowledge-base 下的内置文档），submit/backfill 行为由 mock 验证。
 */
class BuiltinKnowledgeInitializerTest {

    private PgVectorRepository repository;
    private KnowledgeImportService importService;
    private KnowledgeMetadataLoader metadataLoader;
    private RagProperties ragProperties;
    private BuiltinKnowledgeInitializer initializer;
    private final List<Runnable> queued = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(PgVectorRepository.class);
        importService = mock(KnowledgeImportService.class);
        metadataLoader = mock(KnowledgeMetadataLoader.class);
        ragProperties = new RagProperties();
        when(metadataLoader.load()).thenReturn(new KnowledgeMetadataLoader.MetadataCatalog(
                DocMetadata.BUILTIN_FALLBACK, Map.of()));
        when(repository.countDocsByDomain()).thenReturn(Map.of());
        initializer = new BuiltinKnowledgeInitializer(repository, importService, metadataLoader, ragProperties);

        // executor 入队不立即执行：run() 后手动执行扫描任务
        var executor = mock(ExecutorService.class);
        doAnswer(inv -> {
            queued.add(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));
        ReflectionTestUtils.setField(initializer, "importExecutor", executor);

        when(repository.isAvailable()).thenReturn(true);
        when(repository.findByHash(anyString())).thenReturn(null);
    }

    @Test
    void unavailableVectorStoreSkipsWholeScan() {
        when(repository.isAvailable()).thenReturn(false);

        initializer.run(null);
        runQueued();

        verify(repository, never()).findByHash(anyString());
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }

    @Test
    void successRecordsAreBackfilledNotReimported() throws Exception {
        when(repository.findByHash(anyString())).thenReturn(
                new PgVectorRepository.ImportRecord("x.docx", "hash", "builtin", "SUCCESS", 3, null, null,
                        "general", "other"));

        initializer.run(null);
        runQueued();

        verify(importService, times(builtinDocumentCount()))
                .backfillMetadata(anyString(), anyString(), any(DocMetadata.class));
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }

    @Test
    void newDocumentsAreImportedWithResolvedMetadata() throws Exception {
        var metadata = new DocMetadata("ai_industry", "report");
        when(metadataLoader.load()).thenReturn(new KnowledgeMetadataLoader.MetadataCatalog(metadata, Map.of()));

        initializer.run(null);
        runQueued();

        verify(importService, times(builtinDocumentCount()))
                .submit(anyString(), any(byte[].class), eq(SourceType.BUILTIN), eq(metadata));
    }

    private static int builtinDocumentCount() throws Exception {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath:knowledge-base/**");
        return (int) Arrays.stream(resources)
                .map(Resource::getFilename)
                .filter(Objects::nonNull)
                .filter(name -> !"metadata.yaml".equals(name))
                .filter(name -> {
                    var lower = name.toLowerCase(Locale.ROOT);
                    return lower.endsWith(".docx") || lower.endsWith(".txt")
                            || lower.endsWith(".md") || lower.endsWith(".markdown");
                })
                .count();
    }

    private void runQueued() {
        new ArrayList<>(queued).forEach(Runnable::run);
    }
}
