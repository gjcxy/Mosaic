package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * VectorLiterals 单元测试：pgvector 字面量格式的公共基准。
 * 历史教训：必须 Locale.ROOT（中文区域环境的小数点差异会写出非法字面量）、固定 6 位小数。
 */
class VectorLiteralsTest {

    @Test
    void formatsWithSixDecimalsAndCommaSeparated() {
        assertThat(VectorLiterals.toVectorLiteral(new float[]{0.1f, 0.2f, 0.3f}))
                .isEqualTo("[0.100000,0.200000,0.300000]");
    }

    @Test
    void emptyVectorYieldsEmptyBrackets() {
        assertThat(VectorLiterals.toVectorLiteral(new float[0])).isEqualTo("[]");
    }
}
