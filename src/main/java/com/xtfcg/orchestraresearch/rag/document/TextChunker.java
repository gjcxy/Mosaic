package com.xtfcg.orchestraresearch.rag.document;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;

import cn.hutool.core.util.StrUtil;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本分块器（中文感知）
 * <p>
 * 按中文句末标点（。！？；等）与换行切句，贪心聚合到 chunkSize 上限；
 * 新块回退 overlap 字符与上一块重叠，保证上下文连续；
 * 超过 chunkSize 的连续文本（代码块/长 URL）按 chunkSize 硬切。
 */
@Component
public class TextChunker {

    /** 中文句末标点切分：正向后顾保留分隔符 */
    private static final String SENTENCE_SPLIT = "(?<=[。！？!?；;\\n])";

    private final RagProperties ragProperties;

    public TextChunker(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    public List<TextChunk> chunk(String text) {
        if (ragProperties.getChunking().isStructuredEnabled()) {
            return StructuredChunker.chunk(text, ragProperties.getChunkSize(), ragProperties.getChunkOverlap());
        }
        return chunk(text, ragProperties.getChunkSize(), ragProperties.getChunkOverlap());
    }

    /**
     * 分块核心逻辑。
     *
     * @param text      原始文本
     * @param chunkSize 单块最大字符数（必须大于 0）
     * @param overlap   相邻块重叠字符数
     * @return 文本块列表（index 从 0 开始），空文本返回空列表
     */
    List<TextChunk> chunk(String text, int chunkSize, int overlap) {
        // chunkSize 必须为正：为 0 时下面硬切循环的步长恒为 0，会死循环并撑爆内存
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize 必须大于 0，当前值：" + chunkSize);
        }
        if (StrUtil.isBlank(text)) {
            return List.of();
        }
        // 1. 切句 + 超长句硬切
        var sentences = new ArrayList<String>();
        for (String sentence : text.split(SENTENCE_SPLIT)) {
            if (sentence.isBlank()) {
                continue;
            }
            if (sentence.length() > chunkSize) {
                for (int i = 0; i < sentence.length(); i += chunkSize) {
                    sentences.add(sentence.substring(i, Math.min(sentence.length(), i + chunkSize)));
                }
            } else {
                sentences.add(sentence);
            }
        }
        if (sentences.isEmpty()) {
            return List.of();
        }

        // 2. 贪心聚合到 chunkSize，新块回退 overlap 字符
        var chunks = new ArrayList<TextChunk>();
        var current = new StringBuilder();
        for (String sentence : sentences) {
            if (current.length() + sentence.length() > chunkSize && current.length() > 0) {
                chunks.add(new TextChunk(chunks.size(), current.toString()));
                // 从上一块尾部回退 overlap 字符作为新块起点
                int keep = Math.min(Math.max(overlap, 0), current.length());
                current = new StringBuilder(current.substring(current.length() - keep));
                // 回退后仍装不下当前句（单句接近 chunkSize）则放弃重叠
                if (current.length() + sentence.length() > chunkSize) {
                    current.setLength(0);
                }
            }
            current.append(sentence);
        }
        if (current.length() > 0) {
            chunks.add(new TextChunk(chunks.size(), current.toString()));
        }
        return chunks;
    }

    /**
     * 文本块
     */
    public record TextChunk(int index, String text, String heading) {
        public TextChunk(int index, String text) {
            this(index, text, "");
        }
    }
}
