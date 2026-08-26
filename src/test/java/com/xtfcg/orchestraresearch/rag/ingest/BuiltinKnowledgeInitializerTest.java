package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BuiltinKnowledgeInitializer 单元测试：
 * SUCCESS 记录跳过 / PENDING·FAILED 残留重导 / 向量库不可用整体跳过。
 * 扫描使用真实 classpath（knowledge-base 下 5 个内置文档），submit 行为由 mock 验证。
 */
class BuiltinKnowledgeInitializerTest {

    private PgVectorRepository repository;
    private KnowledgeImportService importService;
    private BuiltinKnowledgeInitializer initializer;
    private final List<Runnable> queued = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(PgVectorRepository.class);
        importService = mock(KnowledgeImportService.class);
        initializer = new BuiltinKnowledgeInitializer(repository, importService);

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
        verify(importService, never()).submit(anyString(), any(byte[].class), any());
    }

    @Test
    void successRecordsAreSkipped() {
        when(repository.findByHash(anyString())).thenReturn(
                new PgVectorRepository.ImportRecord("x.docx", "hash", "builtin", "SUCCESS", 3, null, null));

        initializer.run(null);
        runQueued();

        // 5 个内置文档全部命中 SUCCESS，无一提交导入
        verify(repository, atLeastOnce()).findByHash(anyString());
        verify(importService, never()).submit(anyString(), any(byte[].class), any());
    }

    @Test
    void pendingOrFailedRecordsAreReimported() {
        when(repository.findByHash(anyString())).thenReturn(
                new PgVectorRepository.ImportRecord("x.docx", "hash", "builtin", "FAILED", 0, "超时", null));

        initializer.run(null);
        runQueued();

        // 5 个内置文档全部走重导（PENDING/FAILED 残留不视为已导入）
        verify(importService, org.mockito.Mockito.times(5))
                .submit(anyString(), any(byte[].class), eq(SourceType.BUILTIN));
    }

    @Test
    void newDocumentsAreImportedAsBuiltin() {
        initializer.run(null);
        runQueued();

        // 无导入记录 → 全部提交导入，且来源必须为 BUILTIN
        verify(importService, org.mockito.Mockito.times(5))
                .submit(anyString(), any(byte[].class), eq(SourceType.BUILTIN));
    }

    private void runQueued() {
        new ArrayList<>(queued).forEach(Runnable::run);
    }
}
