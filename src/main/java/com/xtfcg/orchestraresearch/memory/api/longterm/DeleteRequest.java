package com.xtfcg.orchestraresearch.memory.api.longterm;

/** 删除请求：actor/reason 为空时使用默认值。 */
public record DeleteRequest(String actor, String reason, boolean purge) {

    public String resolvedActor() {
        return actor == null || actor.isBlank() ? "admin" : actor;
    }

    public String resolvedReason() {
        return reason == null || reason.isBlank() ? (purge ? "物理删除" : "软删除") : reason;
    }
}
