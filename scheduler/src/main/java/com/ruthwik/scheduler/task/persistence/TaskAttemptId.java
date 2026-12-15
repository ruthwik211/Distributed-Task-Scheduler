package com.ruthwik.scheduler.task.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class TaskAttemptId implements Serializable {
  @Column(name = "task_id")
  UUID taskId;

  @Column(name = "attempt_number")
  int attemptNumber;

  protected TaskAttemptId() {}

  public TaskAttemptId(UUID taskId, int attemptNumber) {
    this.taskId = taskId;
    this.attemptNumber = attemptNumber;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof TaskAttemptId a
        && Objects.equals(taskId, a.taskId)
        && attemptNumber == a.attemptNumber;
  }

  @Override
  public int hashCode() {
    return Objects.hash(taskId, attemptNumber);
  }
}
