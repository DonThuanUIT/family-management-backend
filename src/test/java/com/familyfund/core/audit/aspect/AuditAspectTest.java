package com.familyfund.core.audit.aspect;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.audit.snapshot.AuditSnapshotProvider;
import com.familyfund.core.audit.writer.AuditLogWriter;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class AuditAspectTest {

    @Mock
    private AuditSnapshotProvider snapshotProvider;

    @Mock
    private AuditLogWriter auditLogWriter;

    @Mock
    private CurrentUserProvider currentUserProvider;

    private TestAuditedService proxy;

    record CreatedBranchResult(String id) {}
    record UpdatedClanResult(String clanId) {}

    interface TestAuditedService {
        String updateBranch(String branchId, String newName);
        String createBranch(String branchName);
        CreatedBranchResult createBranchObject(String branchName);
        void deleteBranch(String branchId);
        void auditClanBanking(String clanId);
        UpdatedClanResult updateCurrentClanBanking();
    }

    static class TestAuditedServiceImpl implements TestAuditedService {
        @Override
        @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.BRANCH, entityId = "#branchId", description = "Update branch")
        public String updateBranch(String branchId, String newName) {
            return "updated:" + branchId;
        }

        @Override
        @Audited(action = AuditAction.CREATE, entityType = AuditEntityType.BRANCH, entityId = "#result", description = "Create branch")
        public String createBranch(String branchName) {
            return "BR_NEW_01";
        }

        @Override
        @Audited(action = AuditAction.CREATE, entityType = AuditEntityType.BRANCH, entityId = "#result.id", description = "Create branch object")
        public CreatedBranchResult createBranchObject(String branchName) {
            return new CreatedBranchResult("BR_OBJ_01");
        }

        @Override
        @Audited(action = AuditAction.DELETE, entityType = AuditEntityType.BRANCH, entityId = "#branchId", description = "Delete branch")
        public void deleteBranch(String branchId) {
            // delete
        }

        @Override
        @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.CLAN, entityId = "#clanId", description = "Update clan")
        public void auditClanBanking(String clanId) {
            // no snapshot provider for CLAN
        }

        @Override
        @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.CLAN, entityId = "#result.clanId", description = "Update clan banking")
        public UpdatedClanResult updateCurrentClanBanking() {
            return new UpdatedClanResult("CLAN_TEST");
        }
    }

    @BeforeEach
    void setUp() {
        TenantContext.setClanId("CLAN_TEST");
        lenient().when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_ACTOR_01"));
        when(snapshotProvider.supports()).thenReturn(AuditEntityType.BRANCH);

        AuditAspect aspect = new AuditAspect(List.of(snapshotProvider), auditLogWriter, currentUserProvider);

        AspectJProxyFactory factory = new AspectJProxyFactory(new TestAuditedServiceImpl());
        factory.addAspect(aspect);
        this.proxy = factory.getProxy();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("Should capture pre- and post-snapshots and write audit log on update when state changed")
    void shouldCaptureSnapshotsOnUpdate() {
        Map<String, Object> preState = Map.of("branchId", "BR_01", "branchName", "Old Name");
        Map<String, Object> postState = Map.of("branchId", "BR_01", "branchName", "New Name");

        when(snapshotProvider.snapshot("BR_01", "CLAN_TEST"))
                .thenReturn(Optional.of(preState))
                .thenReturn(Optional.of(postState));

        String result = proxy.updateBranch("BR_01", "New Name");

        assertEquals("updated:BR_01", result);
        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.UPDATE),
                eq(AuditEntityType.BRANCH),
                eq("BR_01"),
                isNull(),
                eq(preState),
                eq(postState),
                any(),
                eq("Update branch")
        );
    }

    @Test
    @DisplayName("Should skip writing audit log when pre and post states are identical")
    void shouldSkipLogWhenStateIsIdentical() {
        Map<String, Object> sameState = Map.of("branchId", "BR_01", "branchName", "Same Name");

        when(snapshotProvider.snapshot("BR_01", "CLAN_TEST"))
                .thenReturn(Optional.of(sameState))
                .thenReturn(Optional.of(sameState));

        proxy.updateBranch("BR_01", "Same Name");

        verify(auditLogWriter, never()).writeLog(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Should write audit log on CREATE with post-snapshot only")
    void shouldWriteLogOnCreate() {
        Map<String, Object> createdState = Map.of("branchId", "BR_NEW_01", "branchName", "Chi nhánh 1");

        when(snapshotProvider.snapshot("BR_NEW_01", "CLAN_TEST"))
                .thenReturn(Optional.of(createdState));

        String result = proxy.createBranch("Chi nhánh 1");

        assertEquals("BR_NEW_01", result);
        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.CREATE),
                eq(AuditEntityType.BRANCH),
                eq("BR_NEW_01"),
                isNull(),
                isNull(),
                eq(createdState),
                any(),
                eq("Create branch")
        );
    }

    @Test
    @DisplayName("Should write audit log on DELETE with pre-snapshot only")
    void shouldWriteLogOnDelete() {
        Map<String, Object> existingState = Map.of("branchId", "BR_DEL_01", "branchName", "To be deleted");

        when(snapshotProvider.snapshot("BR_DEL_01", "CLAN_TEST"))
                .thenReturn(Optional.of(existingState));

        proxy.deleteBranch("BR_DEL_01");

        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.DELETE),
                eq(AuditEntityType.BRANCH),
                eq("BR_DEL_01"),
                isNull(),
                eq(existingState),
                isNull(),
                any(),
                eq("Delete branch")
        );
    }

    @Test
    @DisplayName("#274: AuditAspect ignores spoofed X-Forwarded-For and logs entities without snapshot provider")
    void shouldUseRemoteAddrAndLogWithoutSnapshotProvider() {
        org.springframework.mock.web.MockHttpServletRequest req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setRemoteAddr("198.51.100.42");
        req.addHeader("X-Forwarded-For", "127.0.0.1");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(req));

        proxy.auditClanBanking("CLAN_TEST");

        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.UPDATE),
                eq(AuditEntityType.CLAN),
                eq("CLAN_TEST"),
                isNull(),
                isNull(),
                isNull(),
                eq("198.51.100.42"),
                eq("Update clan")
        );
    }

    @Test
    @DisplayName("#274: AuditAspect skips persisting when no authenticated actor is present")
    void shouldSkipWhenNoAuthenticatedActor() {
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.empty());

        proxy.auditClanBanking("CLAN_TEST");

        verify(auditLogWriter, never()).writeLog(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Should resolve nested #result.id expression after execution without pre-execution failure")
    void shouldResolveNestedResultExpressionPostExecution() {
        Map<String, Object> createdState = Map.of("branchId", "BR_OBJ_01", "branchName", "Chi mới");
        when(snapshotProvider.snapshot("BR_OBJ_01", "CLAN_TEST")).thenReturn(Optional.of(createdState));

        CreatedBranchResult result = proxy.createBranchObject("Chi mới");

        assertEquals("BR_OBJ_01", result.id());
        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.CREATE),
                eq(AuditEntityType.BRANCH),
                eq("BR_OBJ_01"),
                isNull(),
                isNull(),
                eq(createdState),
                any(),
                eq("Create branch object")
        );
    }

    @Test
    @DisplayName("Should resolve tenant clanId pre-execution for CLAN updates using #result.clanId")
    void shouldCapturePreAndPostSnapshotsForClanUpdateWithResultExpression() {
        AuditSnapshotProvider clanSnapshotProvider = mock(AuditSnapshotProvider.class);
        when(clanSnapshotProvider.supports()).thenReturn(AuditEntityType.CLAN);
        Map<String, Object> preState = Map.of("clanId", "CLAN_TEST", "bankAccountNumber", "111");
        Map<String, Object> postState = Map.of("clanId", "CLAN_TEST", "bankAccountNumber", "222");
        when(clanSnapshotProvider.snapshot("CLAN_TEST", "CLAN_TEST"))
                .thenReturn(Optional.of(preState))
                .thenReturn(Optional.of(postState));

        AuditAspect aspect = new AuditAspect(List.of(clanSnapshotProvider), auditLogWriter, currentUserProvider);
        AspectJProxyFactory factory = new AspectJProxyFactory(new TestAuditedServiceImpl());
        factory.addAspect(aspect);
        TestAuditedService clanProxy = factory.getProxy();

        UpdatedClanResult result = clanProxy.updateCurrentClanBanking();

        assertEquals("CLAN_TEST", result.clanId());
        verify(auditLogWriter).writeLog(
                eq("CLAN_TEST"),
                eq("ACC_ACTOR_01"),
                eq(AuditAction.UPDATE),
                eq(AuditEntityType.CLAN),
                eq("CLAN_TEST"),
                isNull(),
                eq(preState),
                eq(postState),
                any(),
                eq("Update clan banking")
        );
    }
}
