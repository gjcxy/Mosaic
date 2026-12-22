package com.xtfcg.orchestraresearch.cache;

/**
 * 线程级缓存旁路：评测/延迟测量等场景显式跳过缓存（如 /knowledge/benchmark）。
 * 支持嵌套 open/close，close 时恢复原状态。
 */
public final class CacheBypass {

    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();

    private CacheBypass() {
    }

    public static boolean isActive() {
        return Boolean.TRUE.equals(BYPASS.get());
    }

    public static Scope open() {
        var previous = BYPASS.get();
        BYPASS.set(Boolean.TRUE);
        return () -> {
            if (previous == null) {
                BYPASS.remove();
            } else {
                BYPASS.set(previous);
            }
        };
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
