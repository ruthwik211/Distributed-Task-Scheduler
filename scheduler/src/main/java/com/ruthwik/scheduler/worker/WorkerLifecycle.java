package com.ruthwik.scheduler.worker;

import com.ruthwik.scheduler.config.WorkerProperties;
import com.ruthwik.scheduler.delivery.WebhookClient;
import com.ruthwik.scheduler.task.domain.AttemptToken;
import com.ruthwik.scheduler.task.domain.TaskClaim;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
public class WorkerLifecycle implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(WorkerLifecycle.class);
  private final UUID workerId = UUID.randomUUID();
  private final AtomicBoolean running = new AtomicBoolean();
  private final Object handoffGate = new Object();
  private static final long PRODUCER_STOP_WAIT_SECONDS = 3;
  private final Semaphore permits;
  private final ConcurrentHashMap<AttemptToken, OwnedWork> active = new ConcurrentHashMap<>();
  private final AtomicInteger highWater = new AtomicInteger();
  private final AtomicInteger executing = new AtomicInteger(), maxExecuting = new AtomicInteger();
  private final LongAdder claimedTasks = new LongAdder(),
      recoveredTasks = new LongAdder(),
      successfulCompletions = new LongAdder();
  private long lastMetricsAt = System.nanoTime();
  private final LongAdder polls = new LongAdder(),
      emptyPolls = new LongAdder(),
      failures = new LongAdder(),
      stale = new LongAdder();
  private final LongAdder abandonedOnStop = new LongAdder(),
      renewalBatches = new LongAdder(),
      renewedTokens = new LongAdder(),
      unrenewedTokens = new LongAdder(),
      renewalNanos = new LongAdder();
  private final WorkerProperties properties;
  private final TaskStateRepository repository;
  private final WebhookClient client;
  private final ThreadPoolTaskExecutor executor;
  private final ScheduledExecutorService poller, heartbeat, recovery;
  private final WorkerFailureHook hook;

  public WorkerLifecycle(
      WorkerProperties properties,
      TaskStateRepository repository,
      WebhookClient client,
      ThreadPoolTaskExecutor executor,
      @Qualifier("pollScheduler") ScheduledExecutorService poller,
      @Qualifier("heartbeatScheduler") ScheduledExecutorService heartbeat,
      @Qualifier("recoveryScheduler") ScheduledExecutorService recovery,
      WorkerFailureHook hook) {
    this.properties = properties;
    this.repository = repository;
    this.client = client;
    this.executor = executor;
    this.poller = poller;
    this.heartbeat = heartbeat;
    this.recovery = recovery;
    this.hook = hook;
    permits = new Semaphore(properties.concurrency());
  }

  @Override
  public void start() {
    if (!running.compareAndSet(false, true)) return;
    log.info("Worker started workerId={} capacity={}", workerId, properties.concurrency());
    poller.scheduleWithFixedDelay(
        () -> guarded("poll", this::poll),
        0,
        properties.pollInterval().toMillis(),
        TimeUnit.MILLISECONDS);
    heartbeat.scheduleWithFixedDelay(
        () -> guarded("heartbeat", this::renew),
        0,
        properties.heartbeatInterval().toMillis(),
        TimeUnit.MILLISECONDS);
    recovery.scheduleWithFixedDelay(
        () -> guarded("recovery", this::recoverAndReport),
        0,
        properties.recoveryInterval().toMillis(),
        TimeUnit.MILLISECONDS);
  }

  private void guarded(String operation, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException e) {
      failures.increment();
      log.warn("Worker operation failed workerId={} operation={}", workerId, operation, e);
    }
  }

  void poll() {
    if (!running.get()) return;
    int reserved = 0;
    while (reserved < properties.batchSize() && permits.tryAcquire()) reserved++;
    if (reserved == 0) return;
    int reservedNow = properties.concurrency() - permits.availablePermits();
    int previousHigh = highWater.getAndAccumulate(reservedNow, Math::max);
    if (reservedNow > previousHigh)
      log.info("Worker capacity high-water workerId={} maxReserved={}", workerId, reservedNow);
    List<TaskClaim> claims;
    try {
      polls.increment();
      claims = repository.claimDueTasks(workerId, reserved, properties.leaseDuration().toMillis());
    } catch (RuntimeException e) {
      permits.release(reserved);
      throw e;
    }
    permits.release(reserved - claims.size());
    claimedTasks.add(claims.size());
    if (claims.isEmpty()) emptyPolls.increment();
    for (var claim : claims) {
      var work = new OwnedWork(claim);
      try {
        // No DB/HTTP work under this lock. Stop closes this gate before touching executors.
        synchronized (handoffGate) {
          if (!running.get()) {
            abandonedOnStop.increment();
            work.release();
            continue;
          }
          active.put(claim.token(), work);
          executor.execute(work);
        }
      } catch (RuntimeException e) {
        try {
          repository.rejectDispatchIfOwned(claim.token());
        } catch (RuntimeException failure) {
          log.warn("Rejected claim left recoverable token={}", claim.token(), failure);
        } finally {
          work.release();
        }
      }
    }
  }

  private void renew() {
    var tokens = List.copyOf(active.keySet());
    if (tokens.isEmpty()) return;
    long started = System.nanoTime();
    renewalBatches.increment();
    try {
      var renewed = repository.renewActiveLeases(tokens, properties.leaseDuration().toMillis());
      renewedTokens.add(renewed.size());
      // Includes lock skips and completed snapshot entries: do not label all these as stale.
      unrenewedTokens.add(tokens.size() - renewed.size());
    } finally {
      renewalNanos.add(System.nanoTime() - started);
    }
  }

  private final class OwnedWork implements Runnable {
    private final TaskClaim claim;
    private final AtomicBoolean released = new AtomicBoolean();

    OwnedWork(TaskClaim claim) {
      this.claim = claim;
    }

    @Override
    public void run() {
      boolean countedExecution = false;
      try {
        if (!repository.recordAttemptStarted(claim.token())) {
          stale.increment();
          return;
        }
        countedExecution = true;
        maxExecuting.accumulateAndGet(executing.incrementAndGet(), Math::max);
        hook.at("before-send", claim);
        var result = client.deliver(claim);
        if (result.success()) hook.at("after-success", claim);
        if (!repository.completeIfOwned(claim.token(), result)) {
          stale.increment();
          log.info("Stale completion rejected token={}", claim.token());
        } else if (result.success()) {
          successfulCompletions.increment();
        }
      } catch (RuntimeException e) {
        failures.increment();
        log.warn("Attempt left recoverable workerId={} token={}", workerId, claim.token(), e);
      } finally {
        if (countedExecution) executing.decrementAndGet();
        release();
      }
    }

    void release() {
      if (released.compareAndSet(false, true)) {
        active.remove(claim.token(), this);
        permits.release();
      }
    }
  }

  private void recoverAndReport() {
    recoveredTasks.add(repository.recoverExpiredAttempts(properties.recoveryBatchSize()));
    long now = System.nanoTime();
    if (now - lastMetricsAt >= TimeUnit.SECONDS.toNanos(10)) {
      lastMetricsAt = now;
      log.info(
          "WORKER_METRICS workerId={} polls={} emptyPolls={} claimed={} completed={} recovered={} reserved={} active={} executing={} maxReserved={} maxExecuting={} renewalBatches={} renewed={} unrenewed={} renewalMs={}",
          workerId,
          polls.sum(),
          emptyPolls.sum(),
          claimedTasks.sum(),
          successfulCompletions.sum(),
          recoveredTasks.sum(),
          properties.concurrency() - permits.availablePermits(),
          active.size(),
          executing.get(),
          highWater.get(),
          maxExecuting.get(),
          renewalBatches.sum(),
          renewedTokens.sum(),
          unrenewedTokens.sum(),
          renewalNanos.sum() / 1_000_000.0);
    }
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE;
  }

  @Override
  public void stop() {
    synchronized (handoffGate) {
      if (!running.compareAndSet(true, false)) return;
    }
    poller.shutdown();
    recovery.shutdown();
    try {
      // A driver may ignore interruption. Late results see the closed gate and never dispatch.
      if (!poller.awaitTermination(PRODUCER_STOP_WAIT_SECONDS, TimeUnit.SECONDS))
        poller.shutdownNow();
      executor.getThreadPoolExecutor().shutdown();
      if (!executor
          .getThreadPoolExecutor()
          .awaitTermination(properties.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
        heartbeat.shutdownNow();
        interruptExecution();
      }
    } catch (InterruptedException e) {
      poller.shutdownNow();
      interruptExecution();
      Thread.currentThread().interrupt();
    } finally {
      heartbeat.shutdownNow();
      log.info(
          "Worker stopped workerId={} polls={} emptyPolls={} failures={} stale={} maxReserved={} unresolved={} abandonedOnStop={} renewalBatches={} renewedTokens={} unrenewedTokens={} renewalMs={}",
          workerId,
          polls.sum(),
          emptyPolls.sum(),
          failures.sum(),
          stale.sum(),
          highWater.get(),
          active.size(),
          abandonedOnStop.sum(),
          renewalBatches.sum(),
          renewedTokens.sum(),
          unrenewedTokens.sum(),
          renewalNanos.sum() / 1_000_000.0);
    }
  }

  private void interruptExecution() {
    for (var queued : executor.getThreadPoolExecutor().shutdownNow())
      if (queued instanceof OwnedWork work) work.release();
  }

  @Override
  public void stop(Runnable callback) {
    try {
      stop();
    } finally {
      callback.run();
    }
  }

  int availablePermits() {
    return permits.availablePermits();
  }

  int maxReserved() {
    return highWater.get();
  }
}
