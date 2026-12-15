package com.ruthwik.scheduler.task.persistence;

import com.ruthwik.scheduler.delivery.DeliveryResult;
import com.ruthwik.scheduler.delivery.RetryPolicy;
import com.ruthwik.scheduler.task.domain.AttemptOutcome;
import com.ruthwik.scheduler.task.domain.AttemptToken;
import com.ruthwik.scheduler.task.domain.TaskClaim;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TaskStateRepository {
  private final NamedParameterJdbcTemplate jdbc;
  private final RetryPolicy retry;

  public TaskStateRepository(NamedParameterJdbcTemplate jdbc, RetryPolicy retry) {
    this.jdbc = jdbc;
    this.retry = retry;
  }

  private MapSqlParameterSource parameters(AttemptToken token) {
    return new MapSqlParameterSource("id", token.taskId())
        .addValue("worker", token.workerId())
        .addValue("attempt", token.attemptNumber());
  }

  @Transactional
  public List<TaskClaim> claimDueTasks(UUID worker, int capacity, long leaseMs) {
    return jdbc.query(
        """
   WITH candidates AS (
    SELECT id FROM scheduler.tasks WHERE status='PENDING' AND available_at<=statement_timestamp()
    AND attempt_count<max_attempts ORDER BY available_at,id LIMIT :capacity FOR UPDATE SKIP LOCKED
   ), claimed AS (
    UPDATE scheduler.tasks t SET status='RUNNING',worker_id=:worker,
    lease_until=clock_timestamp()+(:lease * INTERVAL '1 millisecond'),
    attempt_count=t.attempt_count+1,updated_at=clock_timestamp()
    FROM candidates c WHERE t.id=c.id RETURNING t.*
   ), history AS (
    INSERT INTO scheduler.task_attempts(task_id,attempt_number,worker_id,eligible_at,claimed_at,outcome)
    SELECT id,attempt_count,worker_id,available_at,clock_timestamp(),'CLAIMED' FROM claimed RETURNING task_id,attempt_number
   )
   SELECT c.* FROM claimed c JOIN history h ON h.task_id=c.id AND h.attempt_number=c.attempt_count
   """,
        new MapSqlParameterSource("worker", worker)
            .addValue("capacity", capacity)
            .addValue("lease", leaseMs),
        (rs, n) ->
            new TaskClaim(
                new AttemptToken(
                    rs.getObject("id", UUID.class), worker, rs.getInt("attempt_count")),
                rs.getString("idempotency_key"),
                rs.getString("payload"),
                rs.getString("run_id")));
  }

  private boolean lockValidOwner(AttemptToken token) {
    var p = parameters(token);
    // Lock first. The second statement evaluates fresh time AFTER any lock wait.
    var ids =
        jdbc.queryForList("SELECT id FROM scheduler.tasks WHERE id=:id FOR UPDATE", p, UUID.class);
    return !ids.isEmpty()
        && Boolean.TRUE.equals(
            jdbc.queryForObject(
                """
    SELECT status='RUNNING' AND worker_id=:worker AND attempt_count=:attempt AND lease_until>clock_timestamp()
    FROM scheduler.tasks WHERE id=:id
    """,
                p,
                Boolean.class));
  }

  @Transactional
  public boolean recordAttemptStarted(AttemptToken token) {
    if (!lockValidOwner(token)) return false;
    return jdbc.update(
            """
   UPDATE scheduler.task_attempts SET started_at=clock_timestamp(),outcome='STARTED'
   WHERE task_id=:id AND worker_id=:worker AND attempt_number=:attempt AND outcome='CLAIMED' AND started_at IS NULL
   """,
            parameters(token))
        == 1;
  }

  @Transactional
  public Set<AttemptToken> renewActiveLeases(List<AttemptToken> tokens, long leaseMs) {
    if (tokens.isEmpty()) return Set.of();
    if (tokens.size() > 128 || leaseMs <= 0)
      throw new IllegalArgumentException("Invalid renewal batch");
    var parameters =
        new MapSqlParameterSource("ids", tokens.stream().map(AttemptToken::taskId).toList());
    // Never let a contended row hold up renewal of the other active attempts.
    var locked =
        jdbc.queryForList(
            """
        SELECT id FROM scheduler.tasks WHERE id IN (:ids)
        ORDER BY id FOR UPDATE SKIP LOCKED
        """,
            parameters,
            UUID.class);
    if (locked.isEmpty()) return Set.of();
    parameters.addValue("locked", locked).addValue("lease", leaseMs);
    var tuples = new ArrayList<String>();
    for (int i = 0; i < tokens.size(); i++) {
      var token = tokens.get(i);
      parameters
          .addValue("id" + i, token.taskId())
          .addValue("worker" + i, token.workerId())
          .addValue("attempt" + i, token.attemptNumber());
      tuples.add("(:id" + i + ",:worker" + i + ",:attempt" + i + ")");
    }
    // This second statement evaluates fresh expiry AFTER row locks have been acquired.
    // Only generated parameter names are concatenated; all token values remain bound.
    return new HashSet<>(
        jdbc.query(
            """
        UPDATE scheduler.tasks SET lease_until=clock_timestamp()+(:lease * INTERVAL '1 millisecond'),
        updated_at=clock_timestamp() WHERE id IN (:locked) AND status='RUNNING'
        AND lease_until>clock_timestamp() AND (id,worker_id,attempt_count) IN (
        """
                + String.join(",", tuples)
                + ") RETURNING id,worker_id,attempt_count",
            parameters,
            (rs, row) ->
                new AttemptToken(
                    rs.getObject("id", UUID.class),
                    rs.getObject("worker_id", UUID.class),
                    rs.getInt("attempt_count"))));
  }

  @Transactional
  public boolean renewActiveLease(AttemptToken token, long leaseMs) {
    if (!lockValidOwner(token)) return false;
    return jdbc.update(
            """
   UPDATE scheduler.tasks SET lease_until=clock_timestamp()+(:lease * INTERVAL '1 millisecond'),updated_at=clock_timestamp()
   WHERE id=:id
   """,
            parameters(token).addValue("lease", leaseMs))
        == 1;
  }

  @Transactional
  public boolean completeIfOwned(AttemptToken token, DeliveryResult result) {
    if (!lockValidOwner(token)) return false;
    var outcome =
        result.success()
            ? AttemptOutcome.SUCCEEDED
            : result.retryable()
                ? AttemptOutcome.RETRYABLE_FAILURE
                : AttemptOutcome.PERMANENT_FAILURE;
    finishLocked(
        token,
        outcome,
        result.success(),
        result.retryable(),
        retry.delay(token.attemptNumber()).toMillis(),
        result.httpStatus(),
        result.error(),
        "STARTED");
    return true;
  }

  @Transactional
  public boolean rejectDispatchIfOwned(AttemptToken token) {
    if (!lockValidOwner(token)) return false;
    finishLocked(
        token,
        AttemptOutcome.DISPATCH_REJECTED,
        false,
        true,
        500,
        null,
        "Execution handoff rejected",
        "CLAIMED");
    return true;
  }

  private void finishLocked(
      AttemptToken token,
      AttemptOutcome outcome,
      boolean success,
      boolean retryable,
      long delay,
      Integer status,
      String error,
      String expected) {
    var p =
        parameters(token)
            .addValue("success", success)
            .addValue("retry", retryable)
            .addValue("delay", delay)
            .addValue("outcome", outcome.name())
            .addValue("http", status, java.sql.Types.INTEGER)
            .addValue("error", error)
            .addValue("expected", expected);
    int changed =
        jdbc.update(
            """
   UPDATE scheduler.tasks SET
    status=CASE WHEN :success THEN 'SUCCEEDED' WHEN :retry AND attempt_count<max_attempts THEN 'PENDING' ELSE 'FAILED' END,
    completed_at=CASE WHEN :success OR NOT :retry OR attempt_count>=max_attempts THEN clock_timestamp() ELSE NULL END,
    available_at=CASE WHEN :retry AND attempt_count<max_attempts THEN clock_timestamp()+(:delay * INTERVAL '1 millisecond') ELSE available_at END,
    worker_id=NULL,lease_until=NULL,updated_at=clock_timestamp(),last_error=:error
   WHERE id=:id AND status='RUNNING' AND worker_id=:worker AND attempt_count=:attempt
   """,
            p);
    int history =
        jdbc.update(
            """
   UPDATE scheduler.task_attempts SET outcome=:outcome,finished_at=clock_timestamp(),http_status=:http,error_message=:error
   WHERE task_id=:id AND worker_id=:worker AND attempt_number=:attempt AND finished_at IS NULL
     AND (:expected='ANY' OR outcome=:expected)
   """,
            p);
    if (changed != 1 || history != 1)
      throw new IllegalStateException("Task/history transition invariant failed");
  }

  @Transactional
  public int recoverExpiredAttempts(int batch) {
    var tokens =
        jdbc.query(
            """
   SELECT id,worker_id,attempt_count FROM scheduler.tasks WHERE status='RUNNING' AND lease_until<=statement_timestamp()
   ORDER BY lease_until,id LIMIT :batch FOR UPDATE SKIP LOCKED
   """,
            Map.of("batch", batch),
            (rs, n) ->
                new AttemptToken(
                    rs.getObject("id", UUID.class),
                    rs.getObject("worker_id", UUID.class),
                    rs.getInt("attempt_count")));
    int recovered = 0;
    for (var token : tokens) {
      if (Boolean.TRUE.equals(
          jdbc.queryForObject(
              "SELECT lease_until<=clock_timestamp() FROM scheduler.tasks WHERE id=:id",
              parameters(token),
              Boolean.class))) {
        finishLocked(
            token,
            AttemptOutcome.LEASE_EXPIRED,
            false,
            true,
            0,
            null,
            "Lease expired; previous effect may exist",
            "ANY");
        recovered++;
      }
    }
    return recovered;
  }
}
