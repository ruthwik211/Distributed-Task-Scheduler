CREATE INDEX idx_tasks_pending_due
ON scheduler.tasks (available_at, id)
WHERE status = 'PENDING';

CREATE INDEX idx_tasks_expired_lease
ON scheduler.tasks (lease_until, id)
WHERE status = 'RUNNING';

CREATE INDEX idx_tasks_run
ON scheduler.tasks (run_id, status);
