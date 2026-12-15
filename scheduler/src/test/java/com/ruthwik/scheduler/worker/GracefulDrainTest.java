package com.ruthwik.scheduler.worker;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import com.ruthwik.scheduler.config.WorkerProperties;
import com.ruthwik.scheduler.delivery.*;
import com.ruthwik.scheduler.task.domain.*;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class GracefulDrainTest {
  @Test
  void heartbeatContinuesWhileProducerStopsAndExecutionDrains() throws Exception {
    var properties =
        new WorkerProperties(
            1,
            1,
            Duration.ofMillis(5),
            Duration.ofSeconds(1),
            Duration.ofMillis(20),
            Duration.ofMillis(50),
            32,
            Duration.ofSeconds(2));
    var repository = mock(TaskStateRepository.class);
    var client = mock(WebhookClient.class);
    var claim =
        new TaskClaim(
            new AttemptToken(UUID.randomUUID(), UUID.randomUUID(), 1), "drain", "{}", null);
    when(repository.claimDueTasks(any(), anyInt(), anyLong()))
        .thenReturn(List.of(claim), List.of());
    when(repository.recordAttemptStarted(any())).thenReturn(true);
    when(repository.renewActiveLeases(anyList(), anyLong())).thenReturn(Set.of(claim.token()));
    when(repository.completeIfOwned(any(), any())).thenReturn(true);
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    when(client.deliver(any()))
        .thenAnswer(
            invocation -> {
              entered.countDown();
              if (!finish.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("test release timed out");
              return DeliveryResult.status(201);
            });
    var config = new WorkerConfiguration();
    var executor = config.taskExecutor(properties);
    executor.initialize();
    var poller = config.pollScheduler();
    var heartbeat = config.heartbeatScheduler();
    var recovery = config.recoveryScheduler();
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
    try (var stopper = Executors.newSingleThreadExecutor()) {
      worker.start();
      assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
      var stopped = stopper.submit((Runnable) worker::stop);
      await().atMost(Duration.ofSeconds(1)).until(() -> !worker.isRunning());
      clearInvocations(repository);
      await()
          .atMost(Duration.ofSeconds(1))
          .untilAsserted(
              () -> verify(repository, atLeast(2)).renewActiveLeases(anyList(), anyLong()));
      verify(repository, never()).claimDueTasks(any(), anyInt(), anyLong());
      assertThat(stopped.isDone()).isFalse();
      finish.countDown();
      stopped.get(3, TimeUnit.SECONDS);
      assertThat(worker.availablePermits()).isEqualTo(1);
      verify(repository).completeIfOwned(claim.token(), DeliveryResult.status(201));
    } finally {
      finish.countDown();
      worker.stop();
      executor.destroy();
      poller.shutdownNow();
      heartbeat.shutdownNow();
      recovery.shutdownNow();
    }
  }
}
