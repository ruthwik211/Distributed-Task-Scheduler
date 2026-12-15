package com.ruthwik.scheduler.task.domain;

public record TaskClaim(AttemptToken token, String idempotencyKey, String payload, String runId) {}
