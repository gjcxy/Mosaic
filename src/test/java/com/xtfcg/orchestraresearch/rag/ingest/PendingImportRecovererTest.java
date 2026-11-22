package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PendingImportRecoverer 单元测试：
 * 落盘文件存在的 UPLOAD 残留自动重导 / 文件缺失标记 FAILED 提示重新上传 /
 * SUCCESS 与 BUILTIN 来源不处理 / 向量库不可用整体跳过。
 */
class PendingImportRecovererTest {

    private PgVectorRepository repository;
    private KnowledgeImportService importService;
    private PendingImportRecoverer recoverer;
    private final List<Runnable> queued = new ArrayList<>();

    @TempDir
    private Path tempDir;

    @BeforeEach
    void setUp() {
        repository = mock(PgVectorRepository.class);
        importService = mock(KnowledgeImportService.class);
        recoverer = new PendingImportRecoverer(repository, importService);

        var executor = mock(ExecutorService.class);
        doAnswer(inv -> {
            queued.add(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));
        ReflectionTestUtils.setField(recoverer, "importExecutor", executor);

        when(repository.isAvailable()).thenReturn(true);
        when(repository.listImportRecords(any(), anyInt(), anyInt())).thenReturn(List.of());
    }

    private void runQueued() {
        queued.forEach(Runnable::run);
    }

    private static PgVectorRepository.ImportRecord record(String hash, String sourceType, String status, String path) {
        return new PgVectorRepository.ImportRecord("a.docx", hash, sourceType, status, 0, null, path,
                "ai_industry", "report");
    }

    @Test
    void uploadResidueWithFileOnDiskIsReimported() throws Exception {
        var file = tempDir.resolve("hash-1.docx");
        Files.write(file, "内容".getBytes());
        when(repository.listImportRecords(any(), anyInt(), anyInt()))
                .thenReturn(List.of(record("hash-1", "upload", "FAILED", file.toString())));

        recoverer.run(null);
        runQueued();

        // 从落盘文件重读并重新提交流水线（字节内容与文件一致）
        var captor = ArgumentCaptor.forClass(byte[].class);
        verify(importService).submit(eq("a.docx"), captor.capture(), eq(SourceType.UPLOAD),
                eq(new DocMetadata("ai_industry", "report")));
        assertThat(new String(captor.getValue())).isEqualTo("内容");
    }

    @Test
    void missingFileIsMarkedFailedWithHint() {
        when(repository.listImportRecords(any(), anyInt(), anyInt()))
                .thenReturn(List.of(record("hash-missing", "upload", "PENDING", "D:\\nonexist\\hash-missing.docx")));

        recoverer.run(null);
        runQueued();

        // 不重导，更新记录为 FAILED 并提示重新上传
        verify(importService, never()).submit(anyString(), any(), any());
        verify(repository).upsertImportRecord(eq("a.docx"), eq("hash-missing"), eq(SourceType.UPLOAD),
                eq(ImportTaskStatus.FAILED.name()), eq(0), anyString(), any(), any());
    }

    @Test
    void successAndBuiltinRecordsAreLeftAlone() {
        when(repository.listImportRecords(any(), anyInt(), anyInt()))
                .thenReturn(List.of(
                        record("hash-ok", "upload", "SUCCESS", null),
                        record("hash-builtin", "builtin", "PENDING", null)));

        recoverer.run(null);
        runQueued();

        // 已成功的不动；BUILTIN 残留由 BuiltinKnowledgeInitializer 从 classpath 覆盖
        verify(importService, never()).submit(anyString(), any(), any());
        verify(repository, never()).upsertImportRecord(anyString(), anyString(), any(), anyString(),
                anyInt(), anyString(), anyString(), any());
    }

    @Test
    void vectorStoreUnavailableSkipsScan() {
        when(repository.isAvailable()).thenReturn(false);

        recoverer.run(null);
        runQueued();

        verify(repository, never()).listImportRecords(any(), anyInt(), anyInt());
    }
}
