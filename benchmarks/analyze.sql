SELECT status, count(*) AS tasks
FROM scheduler.tasks
WHERE run_id = :'run_id'
GROUP BY status ORDER BY status;

SELECT a.outcome, count(*) AS attempts
FROM scheduler.task_attempts a
JOIN scheduler.tasks t ON t.id = a.task_id
WHERE t.run_id = :'run_id'
GROUP BY a.outcome ORDER BY a.outcome;

WITH samples AS (
    SELECT a.task_id,
           EXTRACT(EPOCH FROM (a.claimed_at - a.eligible_at)) * 1000 AS claim_ms,
           EXTRACT(EPOCH FROM (a.started_at - a.claimed_at)) * 1000 AS claim_to_start_ms,
           EXTRACT(EPOCH FROM (a.started_at - a.eligible_at)) * 1000 AS scheduling_ms
    FROM scheduler.task_attempts a
    JOIN scheduler.tasks t ON t.id = a.task_id
    WHERE t.run_id = :'run_id'
      AND a.attempt_number = 1
)
SELECT count(*) AS first_claims,
       count(scheduling_ms) AS measured_starts,
       count(*) FILTER (WHERE scheduling_ms IS NULL) AS claimed_not_started,
       count(*) FILTER (WHERE claim_ms < 0) AS early_claims,
       count(*) FILTER (WHERE scheduling_ms < 0) AS early_starts,
       percentile_cont(0.50) WITHIN GROUP (ORDER BY scheduling_ms) AS p50_ms,
       percentile_cont(0.95) WITHIN GROUP (ORDER BY scheduling_ms) AS p95_ms,
       percentile_cont(0.99) WITHIN GROUP (ORDER BY scheduling_ms) AS p99_ms,
       max(scheduling_ms) AS max_ms,
       percentile_cont(0.95) WITHIN GROUP (ORDER BY claim_ms) AS claim_p95_ms,
       percentile_cont(0.95) WITHIN GROUP (ORDER BY claim_to_start_ms) AS claim_to_start_p95_ms
FROM samples;

WITH run_tasks AS (
    SELECT id, status, completed_at
    FROM scheduler.tasks WHERE run_id = :'run_id'
), starts AS (
    SELECT min(a.started_at) AS first_start
    FROM scheduler.task_attempts a JOIN run_tasks t ON t.id = a.task_id
), totals AS (
    SELECT count(*) AS accepted,
           count(*) FILTER (WHERE status = 'SUCCEEDED') AS successful,
           count(*) FILTER (WHERE status = 'FAILED') AS failed,
           count(*) FILTER (WHERE status IN ('PENDING','RUNNING')) AS unfinished,
           count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled,
           max(completed_at) AS last_completion
    FROM run_tasks
)
SELECT accepted, successful, failed, unfinished, cancelled,
       first_start, last_completion,
       EXTRACT(EPOCH FROM (last_completion - first_start)) AS elapsed_seconds,
       CASE WHEN unfinished = 0 THEN successful::numeric /
          NULLIF(EXTRACT(EPOCH FROM (last_completion - first_start)), 0)
       END AS successful_tasks_per_second
FROM totals CROSS JOIN starts;

WITH expected AS (
    SELECT :'run_id' || ':' || n::text AS key
    FROM generate_series(0, :'expected_count'::int - 1) AS n
)
SELECT count(*) AS intended,
       count(*) FILTER (WHERE t.id IS NOT NULL) AS accepted,
       count(*) FILTER (WHERE t.id IS NULL) AS missing_task_rows,
       count(*) FILTER (WHERE n.idempotency_key IS NULL) AS missing_effects,
       count(*) FILTER (WHERE t.status = 'SUCCEEDED') AS succeeded,
       count(*) FILTER (WHERE t.status = 'SUCCEEDED'
                          AND n.idempotency_key IS NULL) AS success_without_effect,
       count(*) FILTER (WHERE t.id IS NOT NULL AND t.status <> 'SUCCEEDED'
                          AND n.idempotency_key IS NOT NULL) AS effect_without_ack
FROM expected e
LEFT JOIN scheduler.tasks t
    ON t.idempotency_key = e.key AND t.run_id = :'run_id'
LEFT JOIN receiver.notification_inbox n ON n.idempotency_key = e.key;

SELECT d.outcome, count(*) AS receiver_arrivals
FROM receiver.delivery_events d
JOIN scheduler.tasks t ON t.idempotency_key = d.idempotency_key
WHERE t.run_id = :'run_id'
GROUP BY d.outcome ORDER BY d.outcome;

SELECT d.idempotency_key, count(*) AS creation_events
FROM receiver.delivery_events d
JOIN scheduler.tasks t ON t.idempotency_key = d.idempotency_key
WHERE t.run_id = :'run_id' AND d.outcome = 'CREATED'
GROUP BY d.idempotency_key HAVING count(*) > 1;

EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM scheduler.tasks
WHERE status = 'PENDING'
  AND available_at <= statement_timestamp()
ORDER BY available_at, id LIMIT 8;

-- Both directions of reconciliation; no wildcard interpretation of a run identifier.
WITH expected AS (
 SELECT :'run_id'||':'||n::text AS key FROM generate_series(0,:'expected_count'::int-1) n
)
SELECT 'unexpected_task' AS discrepancy,t.idempotency_key
FROM scheduler.tasks t LEFT JOIN expected e ON e.key=t.idempotency_key
WHERE t.run_id=:'run_id' AND e.key IS NULL
UNION ALL
SELECT 'unexpected_effect',i.idempotency_key
FROM receiver.notification_inbox i LEFT JOIN expected e ON e.key=i.idempotency_key
WHERE starts_with(i.idempotency_key,:'run_id'||':') AND e.key IS NULL;

SELECT count(*) AS payload_mismatches
FROM scheduler.tasks t JOIN receiver.notification_inbox i USING(idempotency_key)
WHERE t.run_id=:'run_id' AND t.payload<>i.payload;

SELECT t.id,t.attempt_count,count(a.task_id) AS history_count
FROM scheduler.tasks t LEFT JOIN scheduler.task_attempts a ON a.task_id=t.id
WHERE t.run_id=:'run_id' GROUP BY t.id HAVING t.attempt_count<>count(a.task_id);

SELECT count(*) FILTER(WHERE a.task_id IS NULL) AS no_first_claim,
 count(*) FILTER(WHERE a.started_at IS NULL) AS no_first_start,
 count(*) FILTER(WHERE t.scheduled_at IS NOT NULL AND t.created_at>=t.scheduled_at) AS recorded_creation_after_due
FROM scheduler.tasks t LEFT JOIN scheduler.task_attempts a ON a.task_id=t.id AND a.attempt_number=1
WHERE t.run_id=:'run_id';
