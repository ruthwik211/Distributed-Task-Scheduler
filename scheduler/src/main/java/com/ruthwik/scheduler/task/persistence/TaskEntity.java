package com.ruthwik.scheduler.task.persistence;

import com.ruthwik.scheduler.task.api.TaskResponse;
import com.ruthwik.scheduler.task.domain.TaskStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tasks", schema = "scheduler")
public class TaskEntity {
  @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
  @Column(name = "payload", columnDefinition = "jsonb")
  private com.fasterxml.jackson.databind.JsonNode payload;

  @Column(name = "request_hash", length = 64)
  private String requestHash;

  @Column(name = "run_id", length = 100)
  private String runId;

  @Column(name = "worker_id")
  private UUID workerId;

  @Column(name = "lease_until")
  private Instant leaseUntil;

  @Column(name = "updated_at")
  private Instant updatedAt;

  protected TaskEntity() {}

  @Id
  @Column(name = "id")
  private UUID id;

  @Column(name = "idempotency_key")
  private String idempotencyKey;

  @Enumerated(EnumType.STRING)
  @Column(name = "status")
  private TaskStatus status;

  @Column(name = "scheduled_at")
  private Instant scheduledAt;

  @Column(name = "available_at")
  private Instant availableAt;

  @Column(name = "attempt_count")
  private int attemptCount;

  @Column(name = "max_attempts")
  private int maxAttempts;

  @Column(name = "created_at")
  private Instant createdAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  @Column(name = "last_error")
  private String lastError;

  public TaskResponse response() {
    return new TaskResponse(
        id,
        idempotencyKey,
        status,
        scheduledAt,
        availableAt,
        attemptCount,
        maxAttempts,
        createdAt,
        completedAt,
        lastError);
  }
}
