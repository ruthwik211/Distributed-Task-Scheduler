# Distributed Task Scheduler

Java 21 / Spring Boot 3.5.15 / PostgreSQL one-time notification scheduler. Independent API, worker and receiver JVMs provide durable submission, bounded execution, retry/recovery and receiver idempotency.

See [design](docs/design.md), [runbook](docs/runbook.md), and [measured benchmarks](docs/benchmarks.md).

## Native Windows quickstart

Prerequisites: Java 21 and an existing authorized PostgreSQL project database. Copy .env.example to ignored .env and fill connection settings. Spring itself does not load .env; the launch script does.

```powershell
.\mvnw.cmd verify
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1 -Role api
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1 -Role receiver
Invoke-RestMethod http://127.0.0.1:8080/actuator/health
Invoke-RestMethod http://127.0.0.1:8081/actuator/health
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1 -Role worker -Count 3
```

API migrates scheduler schema; receiver migrates receiver schema. Start workers only after readiness. Local-only HTTP ports: 8080 and 8081. Worker has no HTTP port. Logs/PIDs are in .local. Stop only verified created PIDs; preserve PostgreSQL and all data.

```powershell
$body = @{idempotencyKey='demo-'+[Guid]::NewGuid().ToString('N');payload=@{message='Hello'}} | ConvertTo-Json
$task = Invoke-RestMethod -Method Post http://127.0.0.1:8080/api/v1/tasks -ContentType application/json -Body $body
Invoke-RestMethod "http://127.0.0.1:8080/api/v1/tasks/$($task.id)"
Invoke-RestMethod "http://127.0.0.1:8080/api/v1/tasks/$($task.id)/attempts"
```

Optional scheduledAt is an offset-aware ISO timestamp. maxAttempts defaults to 5 (1..10). runId is bounded metadata and participates in request idempotency. New submission: 202 after commit; identical replay: 200; conflict: 409. POST /api/v1/tasks/{id}/cancel is allowed only before first claim. JSON object payloads are limited to 16 KiB normalized; whole request limit is 32 KiB.

## Configuration

CLI properties are supported, e.g. --scheduler.worker.poll-interval=50ms.

| Property | Default |
|---|---|
| scheduler.worker.concurrency / batch-size | 8 / 8 |
| scheduler.worker.poll-interval | 5ms |
| scheduler.worker.lease-duration / heartbeat-interval | 3s / 1s |
| scheduler.worker.recovery-interval / recovery-batch-size | 200ms / 32 |
| scheduler.worker.shutdown-timeout | 10s |
| scheduler.retry.max-attempts / initial-delay / max-delay | 5 / 500ms / 8s |
| scheduler.delivery.receiver-url | http://127.0.0.1:8081/internal/notifications |
| scheduler.delivery.connect-timeout / request-timeout | 500ms / 2s |
| DB_POOL_SIZE | 8 |

Queue capacity equals concurrency; permits bound queued plus executing ownership together. Retry multiplier is 2. DB sessions use UTC, 2s statement timeout and 500ms lock timeout. Credentials remain local.

## Verification and deployment

verify runs unit tests and Testcontainers tests when Docker is available; unavailable-container tests are explicitly skipped. ExistingDatabaseTest additionally requires RUN_EXISTING_DB_TESTS=true and DB environment variables. Stop workers and finish all pending work first; this suite retains unique test records, including intentional FAILED records.

For Compose, set a verified container-reachable DB_HOST; container localhost is not host localhost. Default services contain no PostgreSQL:

```bash
docker compose config --quiet
docker compose up -d --build api receiver
# Verify both HTTP health endpoints before workers:
docker compose --profile workers up -d --build --scale worker=3 worker
docker compose stop
```

Compose deployment has not been verified. The benchmark runner starts its own API, receiver and workers; stop other project processes first. It requires Node.js, k6, PostgreSQL tools and the built jars:

```powershell
$env:K6 = (Get-Command k6).Source
node benchmarks/final-experiments.mjs horizontal
```

No cron, workflows, arbitrary URLs, auth, Redis, brokers or UI. Local development only. Finite retries plus receiver idempotency do not imply universal exactly-once delivery.
