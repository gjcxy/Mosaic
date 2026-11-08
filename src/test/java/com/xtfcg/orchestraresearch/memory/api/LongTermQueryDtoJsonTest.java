package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteResult;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermQueryDtoJsonTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1L)
                .build();
    }

    @Test
    void recallQueryAndResultRoundTrip() {
        var query = RecallQuery.builder()
                .query("新能源汽车市场")
                .conversationId("conv-1")
                .types(List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC))
                .topK(5)
                .minScore(0.55)
                .maxChars(4000)
                .build();

        var restoredQuery = JSONUtil.toBean(JSONUtil.toJsonStr(query), RecallQuery.class);
        assertThat(restoredQuery.getQuery()).isEqualTo("新能源汽车市场");
        assertThat(restoredQuery.getTypes()).containsExactly(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        assertThat(restoredQuery.getTopK()).isEqualTo(5);
        assertThat(restoredQuery.getMinScore()).isEqualTo(0.55);
        assertThat(restoredQuery.getMaxChars()).isEqualTo(4000);

        var hit = RecallHit.builder()
                .type(MemoryType.SEMANTIC)
                .id(10L)
                .memoryKey("market.size")
                .value("2026 年销量增长 30%")
                .score(0.81)
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .updatedAt(2L)
                .evidence(List.of(evidence()))
                .build();
        var result = RecallResult.builder()
                .hits(List.of(hit))
                .omitted(true)
                .degraded(false)
                .build();

        var restoredResult = JSONUtil.toBean(JSONUtil.toJsonStr(result), RecallResult.class);
        assertThat(restoredResult.getHits()).hasSize(1);
        assertThat(restoredResult.getHits().get(0).getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(restoredResult.getHits().get(0).getMemoryKey()).isEqualTo("market.size");
        assertThat(restoredResult.getHits().get(0).getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(restoredResult.getHits().get(0).getEvidence()).hasSize(1);
        assertThat(restoredResult.isOmitted()).isTrue();
        assertThat(restoredResult.isDegraded()).isFalse();
    }

    @Test
    void writeAndDeleteResultsRoundTrip() {
        var write = WriteResult.builder()
                .outcome(WriteOutcome.UPDATED)
                .memoryId(10L)
                .version(2)
                .auditId(20L)
                .reason("冲突裁决：新值胜出")
                .build();

        var restoredWrite = JSONUtil.toBean(JSONUtil.toJsonStr(write), WriteResult.class);
        assertThat(restoredWrite.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(restoredWrite.getMemoryId()).isEqualTo(10L);
        assertThat(restoredWrite.getVersion()).isEqualTo(2);
        assertThat(restoredWrite.getAuditId()).isEqualTo(20L);

        var delete = DeleteResult.builder()
                .outcome(DeleteOutcome.SOFT_DELETED)
                .auditId(21L)
                .reason("用户要求删除")
                .build();

        var restoredDelete = JSONUtil.toBean(JSONUtil.toJsonStr(delete), DeleteResult.class);
        assertThat(restoredDelete.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(restoredDelete.getAuditId()).isEqualTo(21L);
    }

    @Test
    void memoryQueryRoundTrip() {
        var query = MemoryQuery.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .keyword("增长")
                .limit(20)
                .offset(10)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(query), MemoryQuery.class);
        assertThat(restored.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(restored.getScope()).isEqualTo(MemoryScope.CONVERSATION);
        assertThat(restored.getOwnerKey()).isEqualTo("conv-1");
        assertThat(restored.getKeyword()).isEqualTo("增长");
        assertThat(restored.getLimit()).isEqualTo(20);
        assertThat(restored.getOffset()).isEqualTo(10);
    }
}
