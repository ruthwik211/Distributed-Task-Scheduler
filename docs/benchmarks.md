# Benchmarks

Measured on Windows 11, Intel i5-10500H (12 logical CPUs), 16 GiB RAM, Java 21 and PostgreSQL 17.12 with normal durability enabled. Each worker is an independent JVM on the same host. [Compact evidence](../benchmarks/results/verified-summary.json) contains per-run results, crash samples and test counts. Raw generated logs stay local.

| Experiment | Measured result |
|---|---|
| Delivery under failure | 10,000/10,000 tasks and matching effects; three worker crashes, 22 abandoned tasks recovered; zero missing or duplicate committed effects; 19 duplicate arrivals safely deduplicated |
| Horizontal scaling | Median 95.53 to 396.13 successful tasks/s from one to five workers (4.15x); 10,000 tasks per configuration, three repetitions |
| Scheduling latency | Median run P95 65.96ms at 50ms polling versus 25.97ms at 5ms (60.62% lower); three runs per setting, 30,001 total samples |
| Healthy-peer failover | 160/160 tasks recovered across 20 crashes; 2.99s P95 reassignment; eight stale completions rejected in a separate suspend/resume test |

Scaling uses eight execution permits per worker and a 50ms receiver delay after effect commit. Throughput excludes startup and preload. Latency uses one worker, 50 submissions/s, a two-second future lead and no artificial receiver delay. No accepted task started early.

Recovery includes ten crashes before HTTP and ten after receiver success, with eight owned tasks per crash and two already-running peers. P95 is over task observations clustered within those 20 independent crashes. Under the saturated 10,000-task failure workload, P95 reassignment was 37.65s; available peer capacity matters. Delivery is at least once, with receiver-side idempotency.

Completed scaling runs span checkpoint resumes. One latency run contained 5,001 tasks because k6 scheduled a boundary iteration; all were reconciled. Another run dropped four iterations and was excluded. Later runs preallocated 100 k6 clients instead of 20, keeping the same 50/s load. These are controlled local measurements, not production guarantees.

## Verification

On 15 December 2026, the Maven reactor build passed: 23 tests passed, 7 skipped, 0 failures, 0 errors. The seven skipped container cases passed in a separate earlier run; they were not rerun by this native verification. Existing-database tests use unique retained records and require a drained backlog.

## Reproduce

Build the jars, configure ignored `.env`, and install Node.js, k6 and PostgreSQL tools. Stop other project API/receiver/workers; the runner owns its child JVMs.

```powershell
$env:K6 = (Get-Command k6).Source
node benchmarks/final-experiments.mjs horizontal
node benchmarks/final-experiments.mjs latency
node benchmarks/final-experiments.mjs delivery
node benchmarks/final-experiments.mjs recovery
```

The recovery phase deliberately terminates or suspends only benchmark-created workers. Results are saved under ignored `benchmarks/results/local-*`. The harness supports `PSQL` for an explicit PostgreSQL client path and `BENCHMARK_RESUME_FROM` for completed-run checkpoints. Native orchestration targets Windows.

The `vertical` phase and `index-experiment.sql` are runnable follow-ups; the full vertical sweep and isolated index study have not been completed. CPU/memory/database samples are recorded locally, but no aggregate resource claim is published here. OS SIGTERM drain, Compose deployment, multi-host failures and database high availability remain unverified.
