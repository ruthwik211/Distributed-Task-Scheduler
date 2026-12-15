package com.ruthwik.scheduler.worker;

import com.ruthwik.scheduler.task.domain.TaskClaim;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class WorkerFailureHook {
  private static final Logger log = LoggerFactory.getLogger(WorkerFailureHook.class);
  private final Environment environment;

  public WorkerFailureHook(Environment environment) {
    this.environment = environment;
  }

  public void at(String point, TaskClaim claim) {
    if (!environment.matchesProfiles("benchmark") || claim.token().attemptNumber() != 1) return;
    String holdPrefix = environment.getProperty("benchmark.hold-key-prefix", "");
    if (!holdPrefix.isEmpty()
        && claim.idempotencyKey().startsWith(holdPrefix)
        && point.equals(environment.getProperty("benchmark.hold-point"))) {
      log.info("BENCHMARK_HELD point={} token={} runId={}", point, claim.token(), claim.runId());
      try {
        new java.util.concurrent.CountDownLatch(1).await(30, java.util.concurrent.TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    if (point.equals(environment.getProperty("benchmark.crash-point"))
        && claim.idempotencyKey().equals(environment.getProperty("benchmark.crash-key"))) {
      long delay = environment.getProperty("benchmark.crash-delay-ms", Long.class, 0L);
      if (delay > 0) {
        log.info("BENCHMARK_ARMED token={} delayMs={}", claim.token(), delay);
        try {
          new java.util.concurrent.CountDownLatch(1)
              .await(delay, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      log.error(
          "BENCHMARK_CRASH time={} point={} token={} runId={}",
          java.time.Instant.now(),
          point,
          claim.token(),
          claim.runId());
      Runtime.getRuntime().halt(137);
    }
  }
}
