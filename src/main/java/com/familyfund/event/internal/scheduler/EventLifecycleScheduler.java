package com.familyfund.event.internal.scheduler;

import com.familyfund.event.internal.service.EventLifecycleSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Scheduled worker that advances event lifecycle statuses when registration deadlines or start times pass.
 * Disabled in test suites via {@code app.event.lifecycle-sync.enabled=false}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = "app.event.lifecycle-sync.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class EventLifecycleScheduler {

    private final EventLifecycleSyncService eventLifecycleSyncService;

    @Scheduled(
            fixedDelayString = "${app.event.lifecycle-sync.interval-ms:60000}",
            initialDelayString = "${app.event.lifecycle-sync.initial-delay-ms:30000}"
    )
    public void syncEventLifecycles() {
        try {
            int transitioned = eventLifecycleSyncService.syncEventStatuses(Instant.now());
            if (transitioned > 0) {
                log.info("Event lifecycle sync pass transitioned {} event(s)", transitioned);
            }
        } catch (RuntimeException ex) {
            log.error("Event lifecycle sync pass failed; next scheduled pass will retry", ex);
        }
    }
}
