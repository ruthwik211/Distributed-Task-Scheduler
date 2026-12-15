package com.ruthwik.scheduler.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruthwik.scheduler.config.WorkerProperties;
import com.ruthwik.scheduler.delivery.WebhookClient;
import com.ruthwik.scheduler.task.domain.AttemptToken;
import com.ruthwik.scheduler.task.domain.TaskClaim;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class LateClaimShutdownTest {
  @Test
  void uninterruptibleClaimReturningAfterStopCannotDispatchOrAccessClosingDatasource()
      throws Exception {
    var properties =
        new WorkerProperties(
            1,
            1,
            Duration.ofMillis(5),
            Duration.ofSeconds(3),
            Duration.ofSeconds(1),
            Duration.ofMillis(200),
            32,
            Duration.ofMillis(100));
    var repository = mock(TaskStateRepository.class);
    var client = mock(WebhookClient.class);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var claim =
        new TaskClaim(
            new AttemptToken(UUID.randomUUID(), UUID.randomUUID(), 1), "late", "{}", null);
    when(repository.claimDueTasks(any(), anyInt(), anyLong()))
        .thenAnswer(
            call -> {
              entered.countDown();
              boolean done = false;
              while (!done) {
                try {
                  done = release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                  interrupted.countDown();
                }
              }
              return List.of(claim);
            });
    var configuration = new WorkerConfiguration();
    var executor = configuration.taskExecutor(properties);
    executor.initialize();
    var poller = configuration.pollScheduler();
    var heartbeat = configuration.heartbeatScheduler();
    var recovery = configuration.recoveryScheduler();
    var worker =
        new WorkerLifecycle(
            properties,
            repository,
            client,
            executor,
            poller,
            heartbeat,
            recovery,
            new WorkerFailureHook(new MockEnvironment()));
    try {
      worker.start();
      assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
      worker.stop();
      assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
      assertThat(executor.getThreadPoolExecutor().isShutdown()).isTrue();
      assertThat(worker.availablePermits()).isZero();
      release.countDown();
      await()
          .atMost(Duration.ofSeconds(2))
          .untilAsserted(() -> assertThat(worker.availablePermits()).isEqualTo(1));
      verify(repository, never()).recordAttemptStarted(any());
      verify(repository, never()).rejectDispatchIfOwned(any());
      verifyNoInteractions(client);
      assertThat(executor.getThreadPoolExecutor().getTaskCount()).isZero();
    } finally {
      release.countDown();
      worker.stop();
      executor.destroy();
      poller.shutdownNow();
      heartbeat.shutdownNow();
      recovery.shutdownNow();
    }
  }
}
