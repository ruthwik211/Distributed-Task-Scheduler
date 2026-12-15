package com.ruthwik.scheduler.task.api;

import com.ruthwik.scheduler.task.domain.TaskStatus;
import java.time.Instant;
import java.util.UUID;

public record TaskResponse(
    UUID id,
    String idempotencyKey,
    TaskStatus status,
    Instant scheduledAt,
    Instant availableAt,
    int attemptCount,
    int maxAttempts,
    Instant createdAt,
    Instant completedAt,
    String lastError) {}
