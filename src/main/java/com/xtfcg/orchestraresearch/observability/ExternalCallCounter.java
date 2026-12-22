package com.xtfcg.orchestraresearch.observability;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程级外部调用计数（RAG 检索 / Tavily 查询 / Embedding 批次），
 * 供任务收尾日志输出基线观测数据；任务结束 drain 并清零。
 */
@Component
public class ExternalCallCounter {

    private final AtomicLong ragSearches = new AtomicLong();
    private final AtomicLong tavilyQueries = new AtomicLong();
    private final AtomicLong embeddingCalls = new AtomicLong();
    private final AtomicLong embeddingTexts = new AtomicLong();

    public void ragSearch() {
        ragSearches.incrementAndGet();
    }

    public void tavilyQuery() {
        tavilyQueries.incrementAndGet();
    }

    public void embedding(int textCount) {
        embeddingCalls.incrementAndGet();
        if (textCount > 0) {
            embeddingTexts.addAndGet(textCount);
        }
    }

    /** 返回上次 drain 以来新增调用次数并清零 */
    public Calls drain() {
        return new Calls(
                ragSearches.getAndSet(0),
                tavilyQueries.getAndSet(0),
                embeddingCalls.getAndSet(0),
                embeddingTexts.getAndSet(0));
    }

    public record Calls(long ragSearches, long tavilyQueries, long embeddingCalls, long embeddingTexts) {
        public String summary() {
            return "ragSearch=" + ragSearches
                    + ", tavilyQuery=" + tavilyQueries
                    + ", embeddingCall=" + embeddingCalls
                    + ", embeddingTexts=" + embeddingTexts;
        }
    }
}
