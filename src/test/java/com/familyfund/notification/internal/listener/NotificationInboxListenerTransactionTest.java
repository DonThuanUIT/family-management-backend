package com.familyfund.notification.internal.listener;

import com.familyfund.event.api.event.EventOpenedDomainEvent;
import com.familyfund.event.api.event.RegistrationReviewedDomainEvent;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.api.dto.AccountSummaryDto;
import com.familyfund.identity.api.event.JoinRequestReviewedDomainEvent;
import com.familyfund.identity.api.event.JoinRequestSubmittedDomainEvent;
import com.familyfund.notification.api.NotificationCommand;
import com.familyfund.notification.api.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DB-free Spring transaction verification for {@link NotificationInboxListener} (issue #289):
 * guarantees notifications are suppressed on transaction rollback and dispatched only after commit.
 */
@SpringJUnitConfig(NotificationInboxListenerTransactionTest.Config.class)
@Tag("unit")
class NotificationInboxListenerTransactionTest {

    private static final String CLAN = "CLAN_TX_01";

    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private IdentityRoleCommandService identityRoleCommandService;

    @BeforeEach
    void resetMocks() {
        reset(notificationService, identityRoleCommandService);
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(new AccountSummaryDto("ACC_1", "MEM_1", "0900000001", null, "Active", Set.of("ROLE_CLAN_HEAD"))));
        when(identityRoleCommandService.findAccountByMemberId("MEM_REP"))
                .thenReturn(Optional.of(new AccountSummaryDto("ACC_REP", "MEM_REP", "0900000002", null, "Active", Set.of())));
    }

    @Test
    @DisplayName("rolled-back transaction suppresses all inbox notifications (no phantom notifications)")
    void rollbackProducesNoNotifications() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new EventOpenedDomainEvent(
                    "EVT_1", CLAN, "Giỗ tổ", Instant.now(), "10/03", "Nhà thờ", "ACC_HEAD"));
            eventPublisher.publishEvent(new JoinRequestSubmittedDomainEvent(
                    "JR_SUB_1", "ACC_APP", "Huỳnh CDE", "0867838376", CLAN,
                    "BR_1", "Chi Một", "ExistingBranchLeaf", Instant.now()));
            eventPublisher.publishEvent(new JoinRequestReviewedDomainEvent(
                    "JR_1", "ACC_APP", "0900000003", "Nguyễn Văn Tân", CLAN,
                    "BR_1", "Chi Một", true, null, "MEM_NEW", "ACC_HEAD", Instant.now()));
            eventPublisher.publishEvent(new RegistrationReviewedDomainEvent(
                    "REG_1", "EVT_1", CLAN, "MEM_REP", true, "ACC_HEAD", null, Instant.now()));
            status.setRollbackOnly();
        });

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("committed transaction dispatches all inbox notifications after commit")
    void commitDispatchesNotificationsAfterCommit() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new EventOpenedDomainEvent(
                    "EVT_2", CLAN, "Giỗ tổ", Instant.now(), "10/03", "Nhà thờ", "ACC_HEAD"));
            eventPublisher.publishEvent(new JoinRequestSubmittedDomainEvent(
                    "JR_SUB_2", "ACC_APP", "Huỳnh CDE", "0867838376", CLAN,
                    "BR_1", "Chi Một", "ExistingBranchLeaf", Instant.now()));
            eventPublisher.publishEvent(new JoinRequestReviewedDomainEvent(
                    "JR_2", "ACC_APP", "0900000003", "Nguyễn Văn Tân", CLAN,
                    "BR_1", "Chi Một", false, "Thiếu thông tin", null, "ACC_HEAD", Instant.now()));
            eventPublisher.publishEvent(new RegistrationReviewedDomainEvent(
                    "REG_2", "EVT_2", CLAN, "MEM_REP", false, "ACC_HEAD", "Đã chốt danh sách", Instant.now()));
            verifyNoInteractions(notificationService);
        });

        verify(notificationService, times(4)).notify(any(NotificationCommand.class));
    }

    @Configuration
    @EnableAsync
    @EnableTransactionManagement
    static class Config {

        @Bean
        Executor taskExecutor() {
            return new SyncTaskExecutor();
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                    // no-op in-memory transaction
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                    // no-op in-memory commit
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                    // no-op in-memory rollback
                }
            };
        }

        @Bean
        NotificationService notificationService() {
            return mock(NotificationService.class);
        }

        @Bean
        IdentityRoleCommandService identityRoleCommandService() {
            return mock(IdentityRoleCommandService.class);
        }

        @Bean
        GenealogyQueryService genealogyQueryService() {
            return mock(GenealogyQueryService.class);
        }

        @Bean
        NotificationInboxListener notificationInboxListener(NotificationService notificationService,
                                                            IdentityRoleCommandService identityRoleCommandService,
                                                            GenealogyQueryService genealogyQueryService) {
            return new NotificationInboxListener(notificationService, identityRoleCommandService, genealogyQueryService);
        }
    }
}
