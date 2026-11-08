package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceRefJsonTest {

    @Test
    void jsonRoundTripPreservesEnumAndFields() {
        var original = EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1750000000000L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), EvidenceRef.class);

        assertThat(restored).isEqualTo(original);
    }
}
