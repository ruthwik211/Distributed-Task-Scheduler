package com.ruthwik.scheduler.task.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruthwik.common.CanonicalJson;
import com.ruthwik.scheduler.task.api.SubmitTaskRequest;
import com.ruthwik.scheduler.task.api.TaskAttemptResponse;
import com.ruthwik.scheduler.task.api.TaskResponse;
import com.ruthwik.scheduler.task.domain.TaskStatus;
import com.ruthwik.scheduler.task.persistence.TaskAttemptEntity;
import com.ruthwik.scheduler.task.persistence.TaskAttemptJpaRepository;
import com.ruthwik.scheduler.task.persistence.TaskJpaRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TaskService {
  private final NamedParameterJdbcTemplate jdbc;
  private final TaskJpaRepository tasks;
  private final TaskAttemptJpaRepository attempts;
  private final ObjectMapper mapper;
  private final com.ruthwik.scheduler.delivery.RetryProperties retry;

  public TaskService(
      NamedParameterJdbcTemplate jdbc,
      TaskJpaRepository tasks,
      TaskAttemptJpaRepository attempts,
      ObjectMapper mapper,
      com.ruthwik.scheduler.delivery.RetryProperties retry) {
    this.jdbc = jdbc;
    this.tasks = tasks;
    this.attempts = attempts;
    this.mapper = mapper;
    this.retry = retry;
  }

  public record Submission(UUID id, boolean created) {}

  @Transactional
  public Submission submitTask(SubmitTaskRequest request) {
    CanonicalJson.validateKey(request.idempotencyKey());
    String payload = CanonicalJson.payload(request.payload());
    int budget = request.maxAttempts() == null ? retry.maxAttempts() : request.maxAttempts();
    if (budget < 1 || budget > 10) throw new IllegalArgumentException("maxAttempts must be 1..10");
    if (request.runId() != null && request.runId().length() > 100)
      throw new IllegalArgumentException("runId exceeds 100 characters");
    var semantic = mapper.createObjectNode();
    semantic.set("payload", CanonicalJson.normalize(request.payload()));
    semantic.put(
        "schedule", request.scheduledAt() == null ? "RUN_NOW" : request.scheduledAt().toString());
    semantic.put("maxAttempts", budget);
    semantic.put("runId", request.runId());
    String hash = CanonicalJson.hash(semantic.toString());
    var p =
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID())
            .addValue("key", request.idempotencyKey())
            .addValue("hash", hash)
            .addValue("payload", payload)
            .addValue("run", request.runId())
            .addValue(
                "schedule", request.scheduledAt() == null ? null : request.scheduledAt().toString())
            .addValue("budget", budget);
    var ids =
        jdbc.query(
            """
    INSERT INTO scheduler.tasks(id,idempotency_key,request_hash,payload,run_id,scheduled_at,available_at,max_attempts)
    VALUES (:id,:key,:hash,CAST(:payload AS jsonb),:run,CAST(:schedule AS timestamptz),
      GREATEST(CAST(:schedule AS timestamptz),clock_timestamp()),:budget)
    ON CONFLICT(idempotency_key) DO NOTHING RETURNING id
    """,
            p,
            (rs, n) -> rs.getObject("id", UUID.class));
    if (!ids.isEmpty()) return new Submission(ids.getFirst(), true);
    // A new READ COMMITTED statement sees the winner of a concurrent unique-key insert.
    return jdbc.queryForObject(
        "SELECT id,request_hash FROM scheduler.tasks WHERE idempotency_key=:key",
        p,
        (rs, n) -> {
          if (!hash.equals(rs.getString("request_hash")))
            throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Idempotency key has different semantics");
          return new Submission(rs.getObject("id", UUID.class), false);
        });
  }

  @Transactional(readOnly = true)
  public TaskResponse findTask(UUID id) {
    return tasks
        .findById(id)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found"))
        .response();
  }

  @Transactional(readOnly = true)
  public List<TaskAttemptResponse> findAttemptHistory(UUID id) {
    if (!tasks.existsById(id))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found");
    return attempts.findByIdTaskIdOrderByIdAttemptNumber(id).stream()
        .map(TaskAttemptEntity::response)
        .toList();
  }

  @Transactional
  public void cancelTask(UUID id) {
    int changed =
        jdbc.update(
            """
   UPDATE scheduler.tasks SET status='CANCELLED',completed_at=clock_timestamp(),updated_at=clock_timestamp()
   WHERE id=:id AND status='PENDING' AND attempt_count=0
   """,
            Map.of("id", id));
    if (changed == 0) {
      var states =
          jdbc.queryForList(
              "SELECT status FROM scheduler.tasks WHERE id=:id", Map.of("id", id), String.class);
      if (states.isEmpty())
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found");
      if (!states.getFirst().equals(TaskStatus.CANCELLED.name()))
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Task has already been claimed");
    }
  }
}
