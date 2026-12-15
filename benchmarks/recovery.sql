-- psql -v event_id=... -v run_id=... -v crashed_at=... -v worker_id=...
-- One event per invocation; preserve distinct event count in the external manifest.
SELECT :'event_id' AS event_id,old.task_id,old.attempt_number,old.worker_id,
 old.outcome,next.claimed_at,next.started_at,t.status,
 EXTRACT(EPOCH FROM(next.claimed_at-:'crashed_at'::timestamptz)) AS crash_to_claim_seconds,
 EXTRACT(EPOCH FROM(next.started_at-:'crashed_at'::timestamptz)) AS crash_to_start_seconds,
 CASE WHEN t.status='SUCCEEDED' THEN EXTRACT(EPOCH FROM(t.completed_at-:'crashed_at'::timestamptz)) END AS crash_to_success_seconds
FROM scheduler.task_attempts old
JOIN scheduler.tasks t ON t.id=old.task_id
LEFT JOIN scheduler.task_attempts next ON next.task_id=old.task_id AND next.attempt_number=old.attempt_number+1
WHERE t.run_id=:'run_id' AND old.worker_id=:'worker_id'::uuid
 AND old.claimed_at<=:'crashed_at'::timestamptz
 AND (old.finished_at IS NULL OR old.finished_at>=:'crashed_at'::timestamptz);
