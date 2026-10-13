package com.xtfcg.orchestraresearch.memory;

import java.util.Locale;

/**
 * pgvector 向量字面量格式化（知识块与记忆共用同一格式）。
 * <p>
 * 必须用 {@link Locale#ROOT}：中文区域环境下小数点会按区域格式化，
 * 写出的字面量不再是合法向量（pgvector 侧报错或静默错值）。
 * SQL 中以字符串参数绑定并显式 {@code ?::vector} 强转。
 */
public final class VectorLiterals {

    private VectorLiterals() {
    }

    /**
     * 序列化为 pgvector 字面量 "[a,b,c,...]"（固定 6 位小数）
     */
    public static String toVectorLiteral(float[] vector) {
        var sb = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.6f", vector[i]));
        }
        return sb.append(']').toString();
    }
}
