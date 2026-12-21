package com.familyfund.admin.internal.controller;

import com.familyfund.admin.internal.dto.AdminAccountPageResponse;
import com.familyfund.admin.internal.dto.AdminAccountSummaryResponse;
import com.familyfund.admin.internal.dto.AdminClanPageResponse;
import com.familyfund.admin.internal.dto.AdminClanSummaryResponse;
import com.familyfund.admin.internal.dto.AdminDashboardSummaryResponse;
import com.familyfund.admin.internal.service.SystemAdminService;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class SystemAdminControllerTest {

    private MockMvc mockMvc;

    @Mock
    private SystemAdminService systemAdminService;

    @InjectMocks
    private SystemAdminController controller;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private AdminClanSummaryResponse clan(String status) {
        return new AdminClanSummaryResponse(
                "CLAN_1", "Dòng họ Nguyễn", "Thủy Tổ", "Hà Nội", 1900,
                status, 10, 2, 4, 2, new BigDecimal("80000000.00"), Instant.now());
    }

    private AdminAccountSummaryResponse account(List<String> roles, String status) {
        return new AdminAccountSummaryResponse(
                "ACC_1", null, "Admin", "0900000001", "admin@gtvn.vn",
                null, null, status, roles, roles.contains("ROLE_ADMIN"), Instant.now());
    }

    @Test
    @DisplayName("Controller is strictly annotated with @PreAuthorize(\"hasRole('ADMIN')\")")
    void enforcesRoleAdminAtClassLevel() {
        PreAuthorize preAuthorize = SystemAdminController.class.getAnnotation(PreAuthorize.class);
        assertThat(preAuthorize).isNotNull();
        assertThat(preAuthorize.value()).isEqualTo("hasRole('ADMIN')");
    }

    @Test
    void allSevenEndpointsReturnExpectedContracts() throws Exception {
        when(systemAdminService.getDashboardSummary()).thenReturn(new AdminDashboardSummaryResponse(
                2, 2, 0, 5, 5, 1, 20, 4, 50, new BigDecimal("80000000.00"), List.of(clan("Active"))));
        mockMvc.perform(get("/api/v1/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalClans").value(2));

        when(systemAdminService.listClans(any(), any(), anyInt(), anyInt()))
                .thenReturn(new AdminClanPageResponse(List.of(clan("Active")), 0, 20, 1, 1));
        mockMvc.perform(get("/api/v1/admin/clans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].clanId").value("CLAN_1"));

        when(systemAdminService.updateClanStatus(eq("CLAN_1"), any())).thenReturn(clan("Suspended"));
        mockMvc.perform(patch("/api/v1/admin/clans/CLAN_1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"Suspended\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clanStatus").value("Suspended"));

        when(systemAdminService.listAccounts(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new AdminAccountPageResponse(List.of(account(List.of("ROLE_ADMIN"), "Active")), 0, 20, 1, 1));
        mockMvc.perform(get("/api/v1/admin/accounts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].accountId").value("ACC_1"));

        when(systemAdminService.updateAccountStatus(eq("ACC_1"), any()))
                .thenReturn(account(List.of("ROLE_ADMIN"), "Suspended"));
        mockMvc.perform(patch("/api/v1/admin/accounts/ACC_1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"Suspended\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("Suspended"));

        when(systemAdminService.grantAdminRole("ACC_1"))
                .thenReturn(account(List.of("ROLE_ADMIN"), "Active"));
        mockMvc.perform(post("/api/v1/admin/accounts/ACC_1/admin-role"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.globalAdmin").value(true));

        when(systemAdminService.revokeAdminRole("ACC_1"))
                .thenReturn(account(List.of("ROLE_MEMBER"), "Active"));
        mockMvc.perform(delete("/api/v1/admin/accounts/ACC_1/admin-role"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.globalAdmin").value(false));
    }

    @Test
    void validationAndNotFoundErrorsReturn400And404() throws Exception {
        mockMvc.perform(patch("/api/v1/admin/clans/CLAN_1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"Invalid\"}"))
                .andExpect(status().isBadRequest());

        when(systemAdminService.grantAdminRole("MISSING"))
                .thenThrow(new ResourceNotFoundException("Tài khoản", "accountId", "MISSING"));
        mockMvc.perform(post("/api/v1/admin/accounts/MISSING/admin-role"))
                .andExpect(status().isNotFound());
    }
}
