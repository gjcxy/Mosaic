package com.xtfcg.orchestraresearch.rag.store;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.DeleteByQueryRequest;
import co.elastic.clients.elasticsearch.core.DeleteByQueryResponse;
import co.elastic.clients.elasticsearch.core.UpdateByQueryRequest;
import co.elastic.clients.elasticsearch.core.UpdateByQueryResponse;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.ElasticsearchIndicesClient;
import co.elastic.clients.elasticsearch.indices.ExistsRequest;
import co.elastic.clients.transport.endpoints.BooleanResponse;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EsDocumentStore 单元测试（mock ElasticsearchClient，不依赖真实 ES）：
 * 懒建索引幂等、bulk 写入文档结构与 _id、部分失败仅告警、异常向上抛由调用方降级。
 */
class EsDocumentStoreTest {

    private ElasticsearchClient client;
    private ElasticsearchIndicesClient indices;
    private EsDocumentStore store;

    @BeforeEach
    void setUp() {
        client = mock(ElasticsearchClient.class);
        indices = mock(ElasticsearchIndicesClient.class);
        when(client.indices()).thenReturn(indices);
        store = new EsDocumentStore(client, "knowledge");
    }

    private void stubIndexMissing() throws IOException {
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(false));
    }

    private void stubIndexExists() throws IOException {
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(true));
    }

    private static BulkResponse okResponse() {
        var response = mock(BulkResponse.class);
        when(response.errors()).thenReturn(false);
        return response;
    }

    private static PgVectorRepository.ChunkWithVector chunk(int index, String text) {
        return new PgVectorRepository.ChunkWithVector(index, text, "## 节", new float[]{0.1f, 0.2f});
    }

    @Test
    void ensureIndexCreatesWhenMissing() throws IOException {
        stubIndexMissing();

        store.ensureIndex();

        ArgumentCaptor<CreateIndexRequest> captor = ArgumentCaptor.forClass(CreateIndexRequest.class);
        verify(indices).create(captor.capture());
        assertThat(captor.getValue().index()).isEqualTo("knowledge");
        var props = captor.getValue().mappings().properties();
        assertThat(props).containsKeys("title", "content", "heading", "source_type", "file_hash",
                "chunk_index", "domain", "doc_type");
        // 查询字段全文（text），元信息精确匹配（keyword）
        assertThat(props.get("title").text()).isNotNull();
        assertThat(props.get("heading").text()).isNotNull();
        assertThat(props.get("source_type").keyword()).isNotNull();
        assertThat(props.get("chunk_index").integer()).isNotNull();
        assertThat(props.get("domain").keyword()).isNotNull();
        assertThat(props.get("doc_type").keyword()).isNotNull();
    }

    @Test
    void ensureIndexIsIdempotentWhenExists() throws IOException {
        stubIndexExists();

        store.ensureIndex();
        store.ensureIndex();

        verify(indices, never()).create(any(CreateIndexRequest.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void saveChunksBulkWritesWithHashChunkId() throws IOException {
        stubIndexMissing();
        BulkResponse response = okResponse();
        when(client.bulk(any(BulkRequest.class))).thenReturn(response);

        store.saveChunks("知识库.docx", SourceType.BUILTIN, "abc123",
                List.of(chunk(0, "块0"), chunk(1, "块1")));

        ArgumentCaptor<BulkRequest> captor = ArgumentCaptor.forClass(BulkRequest.class);
        verify(client).bulk(captor.capture());
        var operations = captor.getValue().operations();
        assertThat(operations).hasSize(2);
        // _id = fileHash_chunkIndex（幂等覆盖键）
        assertThat(operations.get(0).index().id()).isEqualTo("abc123_0");
        assertThat(operations.get(1).index().id()).isEqualTo("abc123_1");
        // 文档结构与查询字段对齐
        var doc = (Map<String, Object>) operations.get(0).index().document();
        assertThat(doc.get("title")).isEqualTo("知识库.docx");
        assertThat(doc.get("content")).isEqualTo("块0");
        assertThat(doc.get("heading")).isEqualTo("## 节");
        // 小写：与 pgvector 写入同源（两通道按该字段过滤时必须能同时命中）
        assertThat(doc.get("source_type")).isEqualTo("builtin");
        assertThat(doc.get("file_hash")).isEqualTo("abc123");
        assertThat(doc.get("chunk_index")).isEqualTo(0);
        // 4 参重载走默认标签
        assertThat(doc.get("domain")).isEqualTo("general");
        assertThat(doc.get("doc_type")).isEqualTo("other");
        // 写入前懒建索引
        verify(indices).create(any(CreateIndexRequest.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void saveChunksWritesMetadataFields() throws IOException {
        stubIndexMissing();
        BulkResponse response = okResponse();
        when(client.bulk(any(BulkRequest.class))).thenReturn(response);

        store.saveChunks("知识库.docx", SourceType.BUILTIN, "abc123",
                List.of(chunk(0, "块0")), new DocMetadata("ai_industry", "report"));

        var captor = ArgumentCaptor.forClass(BulkRequest.class);
        verify(client).bulk(captor.capture());
        var doc = (Map<String, Object>) captor.getValue().operations().get(0).index().document();
        assertThat(doc.get("domain")).isEqualTo("ai_industry");
        assertThat(doc.get("doc_type")).isEqualTo("report");
    }

    @Test
    void updateMetadataUsesUpdateByQueryAndRefresh() throws IOException {
        stubIndexExists();
        var response = mock(UpdateByQueryResponse.class);
        when(response.updated()).thenReturn(3L);
        when(client.updateByQuery(any(UpdateByQueryRequest.class))).thenReturn(response);

        var updated = store.updateMetadata("abc123", new DocMetadata("ai_industry", "report"));

        assertThat(updated).isEqualTo(3L);
        var captor = ArgumentCaptor.forClass(UpdateByQueryRequest.class);
        verify(client).updateByQuery(captor.capture());
        var request = captor.getValue();
        assertThat(request.index()).containsExactly("knowledge");
        assertThat(request.refresh()).isTrue();
        assertThat(request.query().term().field()).isEqualTo("file_hash");
        assertThat(request.query().term().value().stringValue()).isEqualTo("abc123");
        assertThat(request.script().source()).contains("ctx._source.domain");
    }

    @Test
    void saveChunksSkipsBulkWhenEmpty() throws IOException {
        store.saveChunks("空.docx", SourceType.UPLOAD, "empty-hash", List.of());

        verify(client, never()).bulk(any(BulkRequest.class));
    }

    @Test
    void bulkErrorsOnlyLogsWarning() throws IOException {
        stubIndexExists();
        var response = mock(BulkResponse.class);
        when(response.errors()).thenReturn(true);
        when(response.items()).thenReturn(List.of(mock(co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem.class)));
        when(client.bulk(any(BulkRequest.class))).thenReturn(response);

        // 部分失败不抛异常，由日志汇总（写入结果以 pgvector 为准）
        store.saveChunks("a.docx", SourceType.UPLOAD, "h", List.of(chunk(0, "块0")));
    }

    @Test
    void esDownPropagatesIOExceptionForCallerDegrade() throws IOException {
        stubIndexExists();
        when(client.bulk(any(BulkRequest.class))).thenThrow(new IOException("es down"));

        assertThatThrownBy(() -> store.saveChunks("a.docx", SourceType.UPLOAD, "h", List.of(chunk(0, "块0"))))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("es down");
    }

    @Test
    void deleteByFileHashRemovesAllChunksOfThatFile() throws IOException {
        stubIndexExists();
        var response = mock(DeleteByQueryResponse.class);
        when(response.deleted()).thenReturn(4L);
        when(client.deleteByQuery(any(DeleteByQueryRequest.class))).thenReturn(response);

        var deleted = store.deleteByFileHash("abc123");

        assertThat(deleted).isEqualTo(4L);
        ArgumentCaptor<DeleteByQueryRequest> captor = ArgumentCaptor.forClass(DeleteByQueryRequest.class);
        verify(client).deleteByQuery(captor.capture());
        var request = captor.getValue();
        assertThat(request.index()).containsExactly("knowledge");
        // 按 file_hash 精确匹配（keyword 字段）：整份文件的块一次性清空
        assertThat(request.query().isTerm()).isTrue();
        assertThat(request.query().term().field()).isEqualTo("file_hash");
        assertThat(request.query().term().value().stringValue()).isEqualTo("abc123");
        // 立即刷新：删除后不得再被全文通道检索到
        assertThat(request.refresh()).isTrue();
    }

    @Test
    void deleteByFileHashTreatsMissingCountAsZero() throws IOException {
        stubIndexExists();
        var response = mock(DeleteByQueryResponse.class);
        when(response.deleted()).thenReturn(null);
        when(client.deleteByQuery(any(DeleteByQueryRequest.class))).thenReturn(response);

        assertThat(store.deleteByFileHash("abc123")).isZero();
    }

    @Test
    void deleteByFileHashPropagatesIOExceptionForCallerDegrade() throws IOException {
        stubIndexExists();
        when(client.deleteByQuery(any(DeleteByQueryRequest.class))).thenThrow(new IOException("es down"));

        assertThatThrownBy(() -> store.deleteByFileHash("abc123"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("es down");
    }
}
