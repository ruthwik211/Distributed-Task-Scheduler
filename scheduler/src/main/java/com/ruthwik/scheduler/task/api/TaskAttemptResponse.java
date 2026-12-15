package com.ruthwik.scheduler.task.api;

import com.ruthwik.scheduler.task.domain.AttemptOutcome;
import java.time.Instant;
import java.util.UUID;

public record TaskAttemptResponse(
    int attemptNumber,
    UUID workerId,
    Instant eligibleAt,
    Instant claimedAt,
    Instant startedAt,
    Instant finishedAt,
    AttemptOutcome outcome,
    Integer httpStatus,
    String errorMessage) {}
