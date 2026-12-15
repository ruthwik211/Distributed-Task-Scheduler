package com.ruthwik.scheduler.task.persistence;

import com.ruthwik.scheduler.task.api.TaskAttemptResponse;
import com.ruthwik.scheduler.task.domain.AttemptOutcome;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "task_attempts", schema = "scheduler")
public class TaskAttemptEntity {
  @EmbeddedId private TaskAttemptId id;

  @Column(name = "worker_id")
  private UUID workerId;

  @Column(name = "eligible_at")
  private Instant eligibleAt;

  @Column(name = "claimed_at")
  private Instant claimedAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  @Enumerated(EnumType.STRING)
  private AttemptOutcome outcome;

  @Column(name = "http_status")
  private Integer httpStatus;

  @Column(name = "error_message")
  private String errorMessage;

  protected TaskAttemptEntity() {}

  public TaskAttemptResponse response() {
    return new TaskAttemptResponse(
        id.attemptNumber,
        workerId,
        eligibleAt,
        claimedAt,
        startedAt,
        finishedAt,
        outcome,
        httpStatus,
        errorMessage);
  }
}
