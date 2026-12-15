package com.ruthwik.scheduler.task.domain;

import java.util.UUID;

public record AttemptToken(UUID taskId, UUID workerId, int attemptNumber) {}
