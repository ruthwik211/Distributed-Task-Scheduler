# Runbook

Use Java 21 and a dedicated PostgreSQL database. Keep normal PostgreSQL durability enabled. Each API, receiver or worker process defaults to eight database connections; budget the combined pools before increasing worker count.

Copy .env.example to ignored .env and fill settings. scripts/start-local.ps1 reads it; Spring itself does not automatically read .env. Start API and receiver, wait for both health endpoints, then workers. Launch manifests in .local record created PIDs. Stop only those verified processes. Windows Stop-Process is abrupt, not graceful shutdown evidence. Do not stop PostgreSQL.

On Windows, the benchmark harness defaults to C:/Program Files/PostgreSQL/17/bin/psql.exe; set PSQL to override it. Use process-local PGPASSWORD or pgpass for manual SQL. SELECT current_database(),version() verifies identity. Preserve existing task, attempt and receiver records when diagnosing failures.

API performs scheduler Flyway migrations; receiver owns its schema/history; workers disable migration and require readiness. Use localhost:8080 and :8081 health endpoints. Workers have no HTTP port. Eight connections per process is the initial pool budget.

Inspect status, attempt history, lease and receiver audit for stuck tasks. Expired ownership should produce LEASE_EXPIRED and another generation if budget remains. FAILED does not prove no effect.

Hooks require benchmark profile:

- Worker benchmark.crash-key plus benchmark.crash-point=before-send or after-success; first attempt only, UTC log then Runtime.halt(137).
- Receiver benchmark.failure-key plus benchmark.fail-first=N, benchmark.permanent-failure=true or benchmark.first-response-delay-ms=2500.
- benchmark.receiver-delay-ms=50 models I/O after the effect transaction commits.
Receiver counters are in memory; keep receiver alive for a selected fault plan. Payload cannot request termination.

The final-experiments runner owns API, receiver and workers: stop project processes and free ports 8080/8081 before starting it. It owns only child JVMs, preserves DB data, saves logs and summary.json, and uses hidden windows. Its stops are abrupt on Windows; workload completion precedes fleet changes except explicit fault experiments. See [benchmarks](benchmarks.md) for commands and measurement limits.

Testcontainers tests clean only their own ephemeral database. ExistingDatabaseTest requires explicit RUN_EXISTING_DB_TESTS=true, DB environment and a quiescent backlog; it creates unique records and retains them. Do not point cleanup fixtures at the owner DB.

Run `mvn verify` for the standard suite, or `scripts/verify-final.ps1` to load `.env` and opt into existing-database tests after stopping workers and draining the backlog. Container tests are skipped when Docker is unavailable. A FAILED scheduler task can have a committed receiver effect; inspect both before resubmitting with a new key.

Compose requires a container-reachable DB_HOST. Start api/receiver, check health, then --profile workers up --scale worker=3. Compose starts no database and its deployment has not been verified. Keep ports bound to localhost; public deployment security is outside this project's scope.
