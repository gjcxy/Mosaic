package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 记忆调试/演示 REST；仅 xtfcg.ai.memory.debug-api.enabled=true 时注册。
 */
@RestController
@RequestMapping("/api/memory")
@ConditionalOnProperty(prefix = "xtfcg.ai.memory.debug-api", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class MemoryAdminController {

    private final MemoryAdminService adminService;
    private final MemoryDemoService demoService;

    @GetMapping("/sessions/{conversationId}")
    public SessionState session(@PathVariable String conversationId) {
        return adminService.session(conversationId);
    }

    @GetMapping("/tasks/{taskId}")
    public MemoryAdminService.TaskDebugView task(@PathVariable String taskId) {
        return adminService.task(taskId);
    }

    @GetMapping("/tasks/{taskId}/partitions")
    public List<GroupPartition> partitions(@PathVariable String taskId) {
        return adminService.partitions(taskId);
    }

    @GetMapping("/long-term")
    public List<MemoryRecord> longTerm(
            @RequestParam(required = false) MemoryType type,
            @RequestParam(required = false) MemoryScope scope,
            @RequestParam(required = false) String ownerKey,
            @RequestParam(name = "key", required = false) String memoryKey,
            @RequestParam(name = "query", required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return adminService.queryLongTerm(MemoryQuery.builder()
                .type(type)
                .scope(scope)
                .ownerKey(ownerKey)
                .memoryKey(memoryKey)
                .keyword(keyword)
                .limit(Math.min(Math.max(limit, 1), 200))
                .offset(Math.max(offset, 0))
                .build());
    }

    @GetMapping("/long-term/{type}/{id}/audit")
    public List<AuditEntry> longTermAudit(@PathVariable MemoryType type, @PathVariable long id) {
        return adminService.longTermAudit(new MemoryRef(type, id));
    }

    @DeleteMapping("/long-term/{type}/{id}")
    public ResponseEntity<DeleteResult> deleteLongTerm(
            @PathVariable MemoryType type,
            @PathVariable long id,
            @RequestParam String reason,
            @RequestParam(defaultValue = "false") boolean purge,
            @RequestParam(defaultValue = "admin") String actor) {
        if (StrUtil.isBlank(reason)) {
            return ResponseEntity.badRequest().build();
        }
        var result = adminService.deleteLongTerm(new MemoryRef(type, id),
                new DeleteRequest(actor, reason, purge));
        return result.getOutcome() == DeleteOutcome.NOT_FOUND
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(result)
                : ResponseEntity.ok(result);
    }

    @GetMapping("/preferences")
    public ResponseEntity<List<UserPreference>> preferences(
            @RequestParam(required = false) MemoryScope scope,
            @RequestParam String ownerKey) {
        if (StrUtil.isBlank(ownerKey)) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(adminService.queryPreferences(new PreferenceQuery(scope, ownerKey)));
    }

    @DeleteMapping("/preferences/{id}")
    public ResponseEntity<DeleteResult> deletePreference(
            @PathVariable long id,
            @RequestParam String reason,
            @RequestParam(defaultValue = "false") boolean purge,
            @RequestParam(defaultValue = "admin") String actor) {
        if (StrUtil.isBlank(reason)) {
            return ResponseEntity.badRequest().build();
        }
        var result = adminService.deletePreference(id, new DeleteRequest(actor, reason, purge));
        return result.getOutcome() == DeleteOutcome.NOT_FOUND
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(result)
                : ResponseEntity.ok(result);
    }

    @GetMapping("/preferences/{id}/audit")
    public List<AuditEntry> preferenceAudit(@PathVariable long id) {
        return adminService.preferenceAudit(id);
    }

    @PostMapping("/demo/merge")
    public WorkingMemoryMergeResult demoMerge(@RequestBody List<GroupPartition> partitions) {
        return demoService.merge(partitions);
    }

    @PostMapping("/demo/promotion")
    public PromotionResult demoPromotion(@RequestBody PromotionDemoRequest request) {
        return demoService.promote(request == null ? List.of() : request.candidates(),
                request == null ? null : request.session());
    }

    @PostMapping("/demo/conflict")
    public MemoryDemoService.ConflictDemoResult demoConflict(@RequestBody ConflictDemoRequest request) {
        return demoService.conflict(request == null ? null : request.current(),
                request == null ? null : request.candidate());
    }

    public record PromotionDemoRequest(List<MemoryCandidate> candidates, SessionState session) {
    }

    public record ConflictDemoRequest(MemoryRecord current, MemoryCandidate candidate) {
    }
}
