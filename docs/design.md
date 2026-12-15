# Implemented design

The reactor builds common serialization safeguards, scheduler and receiver. Two independent Boot jars provide API, worker and receiver processes. Only the worker profile creates execution resources. JPA read models never escape as API responses; JDBC owns mutations through the same datasource/transaction manager.

TaskStateRepository atomically claims due rows using SKIP LOCKED and inserts attempt history. Start, renewal and completion lock the task before checking fresh database time and exact (taskId, workerId, attemptNumber). Completion updates task and history together and rolls back on inconsistent counts. Recovery closes expired attempts, requeues immediately or fails exhausted budgets.

WorkerLifecycle reserves semaphore permits before claims and registers immutable tokens before handoff. The Spring-managed fixed pool has a bounded queue and AbortPolicy. Unused/rejected reservations are released; each runnable removes its exact token and releases once in finally. Ambiguous commits are left recoverable. Separate poll, heartbeat and recovery executors survive runtime errors.

HTTP occurs after the validated start transaction commits, outside DB transactions. The reusable client disables redirects, discards response bodies and bounds the entire response with a timed future. Delivery failure classification is separate from DB outcome persistence. Retry waits are persisted availability timestamps, never sleeps on worker threads.

CanonicalJson sorts nested object keys, preserves array order and normalizes decimal trailing zeros. SHA-256 fingerprints canonical payload, original Instant or RUN_NOW, resolved attempt budget and runId. Receiver hashes only payload. Parser rejects duplicate keys. Requests are bounded to 32 KiB before JSON parsing; normalized payload is bounded to 16 KiB.

Receiver notification_inbox is the business effect. A unique stable key and delivery_events audit commit independently of scheduler state. Conflict audit commits before returning 409. A final FAILED task can still have a committed effect after an ambiguous response.

```mermaid
sequenceDiagram
 participant A as API
 participant D as PostgreSQL
 participant W as Worker
 participant R as Receiver
 A->>D: Durable submission, commit
 W->>D: Claim plus history, commit
 W->>D: Validate token and record start, commit
 W->>R: HTTP stable key
 R->>D: Independent effect and audit commit
 R-->>W: 201 or replay 200
 W->>D: Fenced outcome and history, commit
```

Scheduling delay is DB started_at minus eligible_at. started_at is recorded in the execution thread's start transaction before commit and HTTP. Claim-to-start is not exact executor queue time. Throughput counts successful task IDs over earliest start to latest completion, with unfinished states disclosed.

Shutdown stops the producer, drains with heartbeat alive, then stops renewal. The producer barrier has a bounded three-second wait; unusually long uninterruptible driver stalls remain a validation risk. PostgreSQL remains a single point of failure. Leases cannot stop old in-flight HTTP; finite claims can exhaust without delivery. No cron, workflow, broker, arbitrary destination, retention deletion or public authentication is implemented.
