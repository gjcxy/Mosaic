package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MemoryAdminControllerTest {

    private MemoryAdminService adminService;
    private MemoryDemoService demoService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        adminService = mock(MemoryAdminService.class);
        demoService = mock(MemoryDemoService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new MemoryAdminController(adminService, demoService)).build();
    }

    @Test
    void sessionEndpointReturnsState() throws Exception {
        when(adminService.session("conv-1")).thenReturn(SessionState.builder()
                .conversationId("conv-1").rollingSummary("摘要").build());

        mockMvc.perform(get("/api/memory/sessions/conv-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value("conv-1"))
                .andExpect(jsonPath("$.rollingSummary").value("摘要"));
    }

    @Test
    void longTermQueryMapsAliasesAndClampsLimit() throws Exception {
        when(adminService.queryLongTerm(any())).thenReturn(List.of());

        mockMvc.perform(get("/api/memory/long-term")
                        .param("type", "SEMANTIC")
                        .param("scope", "GLOBAL")
                        .param("ownerKey", "user-1")
                        .param("key", "report.language")
                        .param("query", "中文")
                        .param("limit", "999"))
                .andExpect(status().isOk());

        var captor = ArgumentCaptor.forClass(MemoryQuery.class);
        verify(adminService).queryLongTerm(captor.capture());
        var query = captor.getValue();
        assertThat(query.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(query.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(query.getOwnerKey()).isEqualTo("user-1");
        assertThat(query.getMemoryKey()).isEqualTo("report.language");
        assertThat(query.getKeyword()).isEqualTo("中文");
        assertThat(query.getLimit()).isEqualTo(200);
        assertThat(query.getOffset()).isZero();
    }

    @Test
    void deleteLongTermRequiresReason() throws Exception {
        mockMvc.perform(delete("/api/memory/long-term/SEMANTIC/10")
                        .param("reason", " "))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    void deleteLongTermNotFoundReturns404() throws Exception {
        when(adminService.deleteLongTerm(new MemoryRef(MemoryType.SEMANTIC, 10L),
                new DeleteRequest("admin", "清理", false)))
                .thenReturn(DeleteResult.builder()
                        .outcome(DeleteOutcome.NOT_FOUND).reason("不存在").build());

        mockMvc.perform(delete("/api/memory/long-term/SEMANTIC/10")
                        .param("reason", "清理"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.outcome").value("NOT_FOUND"));
    }

    @Test
    void preferencesRequireOwnerKey() throws Exception {
        mockMvc.perform(get("/api/memory/preferences").param("ownerKey", " "))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    void demosDelegate() throws Exception {
        when(demoService.merge(any())).thenReturn(WorkingMemoryMergeResult.builder()
                .state(TaskState.builder().goal("目标").build()).build());
        when(demoService.promote(any(), any())).thenReturn(PromotionResult.builder().build());
        when(demoService.conflict(any(), any())).thenReturn(
                new MemoryDemoService.ConflictDemoResult(true, "无当前值", null, false));

        mockMvc.perform(post("/api/memory/demo/merge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state.goal").value("目标"));

        mockMvc.perform(post("/api/memory/demo/promotion")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidates\":[{\"type\":\"SEMANTIC\",\"value\":\"v\"}]}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/memory/demo/conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidate\":{\"type\":\"SEMANTIC\",\"value\":\"新值\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidateWins").value(true))
                .andExpect(jsonPath("$.persisted").value(false));

        verify(demoService).merge(any());
        verify(demoService).promote(any(), any());
        verify(demoService).conflict(any(), any());
    }
}
