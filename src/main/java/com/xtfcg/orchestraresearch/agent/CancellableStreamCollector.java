package com.xtfcg.orchestraresearch.agent;

import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * LLM 流式响应订阅助手（协作式取消）。
 * <p>
 * 替代 {@code collectList().block()} / {@code blockLast()}：手动订阅 + 轮询取消标记，
 * 取消时将阻塞中的流式调用升级为可中断——收到取消请求即 {@link Disposable#dispose()} 主动断开
 * 底层订阅（HTTP 流随之关闭）并抛 {@link TaskCancelledException}，取消延迟 ≈ 单次轮询间隔（100ms）。
 * <p>
 * 错误语义与 block 一致：流自然结束时若携带错误原样抛出；线程被中断时抛 IllegalStateException。
 * 订阅方无需（也无法）通过 interrupt 工作线程来取消——这符合本项目的协作式取消原则。
 */
public final class CancellableStreamCollector {

    /** 取消标记轮询间隔：毫秒级取消延迟，且不会把事件线程饿死 */
    private static final long POLL_INTERVAL_MS = 100L;

    private CancellableStreamCollector() {
    }

    /**
     * 收集流式响应的全部 chunk（自然结束时返回列表，取消时抛 TaskCancelledException）。
     * 等价的旧实现：{@code flux.collectList().block()}（不可取消）。
     *
     * @param flux      流式响应源
     * @param cancelled 取消标记提供者（返回 true 表示应中断并取消）
     */
    public static <T> List<T> collect(Flux<T> flux, BooleanSupplier cancelled) {
        var list = new ArrayList<T>();
        consume(flux, list::add, cancelled);
        return list;
    }

    /**
     * 消费流式响应的每个 chunk（用于边收边推送：打字机增量文本等），自然结束或出错时返回，
     * 取消时抛 TaskCancelledException。
     * <p>
     * 订阅并发注意：doOnNext 语义的 chunk 回调在源线程（WebClient 事件线程）顺序执行，
     * 与旧 {@code doOnNext(...).blockLast()} 一致；回调内的累积器/推送需线程安全
     * （单订阅者顺序发射下 StringBuilder 追加安全，推送走线程安全的 sendMessage）。
     *
     * @param flux      流式响应源
     * @param onNext    chunk 回调（异常抛给流，按 onError 处理）
     * @param cancelled 取消标记提供者
     */
    public static <T> void consume(Flux<T> flux, Consumer<T> onNext, BooleanSupplier cancelled) {
        // 早退检查：订阅前已取消则不再发起底层请求（含 429 重试后的下一尝试）
        if (cancelled.getAsBoolean()) {
            throw new TaskCancelledException();
        }
        var errorRef = new AtomicReference<Throwable>();
        var done = new CountDownLatch(1);
        var disposable = flux.subscribe(
                onNext::accept,
                err -> {
                    errorRef.set(err);
                    done.countDown();
                },
                done::countDown);

        while (true) {
            try {
                if (done.await(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                disposable.dispose();
                throw new IllegalStateException("等待LLM流式响应被中断", e);
            }
            if (cancelled.getAsBoolean()) {
                // 取消：主动断开底层订阅（HTTP 流随之关闭），抛取消信号由上层按"任务已取消"收尾
                disposable.dispose();
                throw new TaskCancelledException();
            }
        }
        // 自然结束：释放订阅（幂等），随后把流携带的错误按原样抛出（与 block 语义一致）
        disposable.dispose();
        var error = errorRef.get();
        if (error != null) {
            if (error instanceof RuntimeException re) {
                throw re;
            }
            throw new RuntimeException(error);
        }
    }
}
