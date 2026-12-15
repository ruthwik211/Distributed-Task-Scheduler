package com.ruthwik.scheduler.task.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record SubmitTaskRequest(
    String idempotencyKey,
    JsonNode payload,
    Instant scheduledAt,
    Integer maxAttempts,
    String runId) {}
