package com.familyfund.event.internal.service;

import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.event.internal.repository.EventTaskRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.task.deadline-warning.enabled", havingValue = "true", matchIfMissing = true)
class ExpiredTaskTransition {
    private final EventTaskRepository tasks;

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    @Transactional
    public void markOverdue() {
        tasks.transitionExpired(TaskStatus.InProgress, TaskStatus.Overdue, Instant.now());
    }
}
