CREATE SCHEMA IF NOT EXISTS receiver;

CREATE TABLE receiver.notification_inbox (
    idempotency_key   VARCHAR(200) PRIMARY KEY,
    payload_hash      VARCHAR(64) NOT NULL,
    payload           JSONB NOT NULL,
    received_at       TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE receiver.delivery_events (
    event_id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    idempotency_key   VARCHAR(200) NOT NULL,
    received_at       TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    outcome           VARCHAR(24) NOT NULL,
    CONSTRAINT chk_delivery_outcome CHECK (
        outcome IN ('CREATED','DUPLICATE','CONFLICT','RETRYABLE_FAILURE','PERMANENT_FAILURE')
    )
);
CREATE INDEX idx_delivery_events_key
ON receiver.delivery_events (idempotency_key);
