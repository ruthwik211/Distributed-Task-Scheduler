package com.ruthwik.scheduler.task.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskAttemptJpaRepository extends JpaRepository<TaskAttemptEntity, TaskAttemptId> {
  java.util.List<TaskAttemptEntity> findByIdTaskIdOrderByIdAttemptNumber(UUID taskId);
}
