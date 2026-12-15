CREATE SCHEMA IF NOT EXISTS scheduler;

CREATE TABLE scheduler.tasks (
    id                UUID PRIMARY KEY,
    idempotency_key   VARCHAR(200) NOT NULL UNIQUE,
    request_hash      VARCHAR(64) NOT NULL,
    payload           JSONB NOT NULL,
    run_id            VARCHAR(100),
    status            VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    scheduled_at      TIMESTAMPTZ,
    available_at      TIMESTAMPTZ NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    attempt_count     INTEGER NOT NULL DEFAULT 0,
    max_attempts      INTEGER NOT NULL DEFAULT 5,
    worker_id         UUID,
    lease_until       TIMESTAMPTZ,
    completed_at      TIMESTAMPTZ,
    last_error        TEXT,
    CONSTRAINT chk_task_status CHECK (
        status IN ('PENDING','RUNNING','SUCCEEDED','FAILED','CANCELLED')
    ),
    CONSTRAINT chk_task_budget CHECK (
        max_attempts BETWEEN 1 AND 10
        AND attempt_count BETWEEN 0 AND max_attempts
    ),
    CONSTRAINT chk_task_ownership CHECK (
        (status = 'RUNNING' AND worker_id IS NOT NULL
            AND lease_until IS NOT NULL AND attempt_count > 0)
        OR (status <> 'RUNNING' AND worker_id IS NULL AND lease_until IS NULL)
    ),
    CONSTRAINT chk_task_completion CHECK (
        (status IN ('SUCCEEDED','FAILED','CANCELLED')) = (completed_at IS NOT NULL)
    ),
    CONSTRAINT chk_task_pending_budget CHECK (
        status <> 'PENDING' OR attempt_count < max_attempts
    ),
    CONSTRAINT chk_task_cancelled_unstarted CHECK (
        status <> 'CANCELLED' OR attempt_count = 0
    )
);

CREATE TABLE scheduler.task_attempts (
    task_id           UUID NOT NULL REFERENCES scheduler.tasks(id),
    attempt_number    INTEGER NOT NULL,
    worker_id         UUID NOT NULL,
    eligible_at       TIMESTAMPTZ NOT NULL,
    claimed_at        TIMESTAMPTZ NOT NULL,
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ,
    outcome           VARCHAR(32) NOT NULL DEFAULT 'CLAIMED',
    http_status       INTEGER,
    error_message     TEXT,
    PRIMARY KEY (task_id, attempt_number),
    CONSTRAINT chk_attempt_number CHECK (attempt_number > 0),
    CONSTRAINT chk_attempt_outcome CHECK (outcome IN (
        'CLAIMED', 'STARTED', 'SUCCEEDED', 'RETRYABLE_FAILURE',
        'PERMANENT_FAILURE', 'LEASE_EXPIRED', 'DISPATCH_REJECTED'
    )),
    CONSTRAINT chk_attempt_closed CHECK (
        (outcome IN ('CLAIMED','STARTED')) = (finished_at IS NULL)
    )
);
