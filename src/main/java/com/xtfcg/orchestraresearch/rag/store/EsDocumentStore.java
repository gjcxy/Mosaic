package com.xtfcg.orchestraresearch.rag.store;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.DeleteByQueryRequest;
import co.elastic.clients.elasticsearch.core.DeleteByQueryResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.IndexOperation;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.ExistsRequest;
import co.elastic.clients.elasticsearch.indices.PutMappingRequest;
import com.xtfcg.orchestraresearch.rag.SourceType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Elasticsearch 知识文档写入端（混合检索全文通道的写入口）。
 * <p>
 * 与 {@link PgVectorRepository} 并列：pgvector 存向量、ES 存全文，导入流水线双写，
 * 查询侧 RRF 融合两个通道。文档结构（title/content + 元信息）与
 * {@code EsRagSearchService} 的 multiMatch 查询字段对齐。
 * <p>
 * 写入语义：
 * <ul>
 *   <li>懒建索引：首次写入前探测，不存在则创建（显式 mapping）；</li>
 *   <li>幂等：_id = fileHash_chunkIndex，同文件重导按块覆盖，不产生重复文档；</li>
 *   <li>失败抛出 IOException，由调用方（导入流水线）降级，不影响 pgvector 入库结果。</li>
 * </ul>
 */
@Slf4j
@Repository
public class EsDocumentStore {

    /** 与 EsRagSearchService 的查询字段一致（multiMatch fields 列表） */
    private static final String FIELD_TITLE = "title";
    private static final String FIELD_CONTENT = "content";
    private static final String FIELD_HEADING = "heading";
    private static final String FIELD_SOURCE_TYPE = "source_type";
    private static final String FIELD_FILE_HASH = "file_hash";
    private static final String FIELD_CHUNK_INDEX = "chunk_index";

    private final ElasticsearchClient client;
    private final String indexName;

    public EsDocumentStore(ElasticsearchClient client,
                           @Value("${xtfcg.rag.index-name:knowledge}") String indexName) {
        this.client = client;
        this.indexName = indexName;
    }

    /**
     * 批量写入文档分块（_id = fileHash_chunkIndex，重导幂等覆盖）。
     * 索引不存在时自动创建；bulk 部分失败仅告警（条目级错误在日志中汇总）。
     *
     * @param sourceName 文档名（查询侧 title 展示）
     * @param sourceType 来源类型（与 pgvector 同源）
     * @param fileHash   SHA-256 文件指纹（与 pgvector 同源，幂等键）
     * @param chunks     待写入分块（含块序号，与 pgvector 对齐）
     */
    public void saveChunks(String sourceName, SourceType sourceType, String fileHash,
                           List<PgVectorRepository.ChunkWithVector> chunks) throws IOException {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureIndex();

        var operations = new ArrayList<BulkOperation>(chunks.size());
        for (var chunk : chunks) {
            var doc = Map.<String, Object>of(
                    FIELD_TITLE, sourceName,
                    FIELD_CONTENT, chunk.text(),
                    FIELD_HEADING, chunk.heading() == null ? "" : chunk.heading(),
                    // 小写：与 pgvector 写入同源（那边存 builtin/upload），
                    // 否则按 source_type 过滤时只会命中一个通道，静默漏数据
                    FIELD_SOURCE_TYPE, sourceType.name().toLowerCase(Locale.ROOT),
                    FIELD_FILE_HASH, fileHash,
                    FIELD_CHUNK_INDEX, chunk.index());
            operations.add(BulkOperation.of(o -> o.index(
                    new IndexOperation.Builder<Map<String, Object>>()
                            .index(indexName)
                            .id(fileHash + "_" + chunk.index())
                            .document(doc)
                            .build())));
        }
        BulkResponse response = client.bulk(BulkRequest.of(r -> r.operations(operations)));
        if (response.errors()) {
            long failed = response.items().stream().filter(i -> i.error() != null).count();
            log.warn("ES 批量写入部分失败 index={} total={} failed={}",
                    indexName, chunks.size(), failed);
        } else {
            log.info("ES 批量写入成功 index={} chunks={}", indexName, chunks.size());
        }
    }

    /**
     * 按文件指纹删除该文档的全部分块（重导前清理，与
     * {@code PgVectorRepository.deleteByHash} 成对调用）。
     * <p>
     * 必须成对的原因：pgvector 侧是全清后重插，而本类的 {@code _id} 幂等覆盖只覆盖
     * "本次写入的块"——重导若接受的块变少（分块变化，或更多块被判为语义重复），
     * 未被重写的旧块会永久残留，全文通道继续返回 pgvector 里已不存在的内容并参与
     * RRF 融合。删除后立即 refresh，保证清理结果对下一次检索可见。
     *
     * @param fileHash 文件指纹（SHA-256，与写入侧同源）
     * @return 实际删除的文档数（ES 未返回计数时按 0 处理）
     */
    public long deleteByFileHash(String fileHash) throws IOException {
        ensureIndex();
        // 显式构造请求对象再调用（与 saveChunks 的 BulkRequest.of 一致）
        DeleteByQueryRequest request = DeleteByQueryRequest.of(d -> d
                .index(indexName)
                .refresh(true)
                .query(q -> q.term(t -> t
                        .field(FIELD_FILE_HASH)
                        .value(fileHash))));
        DeleteByQueryResponse response = client.deleteByQuery(request);
        var deleted = response.deleted() == null ? 0L : response.deleted();
        log.info("ES 清理旧分块 index={} fileHash={} deleted={}", indexName, fileHash, deleted);
        return deleted;
    }

    /**
     * 索引不存在时创建（懒初始化）。mapping 与查询字段对齐：
     * title/content 全文（text）、source_type/file_hash 精确匹配（keyword）、chunk_index 数值。
     */
    public synchronized void ensureIndex() throws IOException {
        if (client.indices().exists(ExistsRequest.of(r -> r.index(indexName))).value()) {
            putHeadingMapping();
            return;
        }
        client.indices().create(CreateIndexRequest.of(r -> r
                .index(indexName)
                .mappings(m -> m
                        .properties(FIELD_TITLE, p -> p.text(t -> t))
                        .properties(FIELD_CONTENT, p -> p.text(t -> t))
                        .properties(FIELD_HEADING, p -> p.text(t -> t))
                        .properties(FIELD_SOURCE_TYPE, p -> p.keyword(k -> k))
                        .properties(FIELD_FILE_HASH, p -> p.keyword(k -> k))
                        .properties(FIELD_CHUNK_INDEX, p -> p.integer(i -> i)))));
        log.info("已创建 ES 知识库索引: {}", indexName);
    }

    /** 旧索引补 heading mapping；已存在时为 no-op。 */
    private void putHeadingMapping() throws IOException {
        client.indices().putMapping(PutMappingRequest.of(r -> r
                .index(indexName)
                .properties(FIELD_HEADING, p -> p.text(t -> t))));
    }
}
