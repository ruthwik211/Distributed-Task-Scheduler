package com.ruthwik.scheduler.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruthwik.scheduler.config.WorkerProperties;
import com.ruthwik.scheduler.delivery.*;
import com.ruthwik.scheduler.task.domain.*;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class WorkerLifecycleTest {
  TaskStateRepository repository;
  ThreadPoolTaskExecutor executor;
  WorkerLifecycle worker;
  ScheduledExecutorService poller, heartbeat, recovery;

  @BeforeEach
  void setup() {
    repository = mock(TaskStateRepository.class);
    executor = mock(ThreadPoolTaskExecutor.class);
    poller = mock(ScheduledExecutorService.class);
    heartbeat = mock(ScheduledExecutorService.class);
    recovery = mock(ScheduledExecutorService.class);
    var p =
        new WorkerProperties(
            2,
            2,
            Duration.ofMillis(5),
            Duration.ofSeconds(3),
            Duration.ofSeconds(1),
            Duration.ofMillis(200),
            32,
            Duration.ofSeconds(10));
    worker =
        new WorkerLifecycle(
            p,
            repository,
            mock(WebhookClient.class),
            executor,
            poller,
            heartbeat,
            recovery,
            new WorkerFailureHook(new MockEnvironment()));
    worker.start();
  }

  @Test
  void emptyAndFailedClaimsReleasePermitsAndPollingContinues() {
    when(repository.claimDueTasks(any(), eq(2), anyLong()))
        .thenThrow(new IllegalStateException("injected"))
        .thenReturn(List.of());
    assertThatThrownBy(worker::poll).isInstanceOf(IllegalStateException.class);
    assertThat(worker.availablePermits()).isEqualTo(2);
    worker.poll();
    assertThat(worker.availablePermits()).isEqualTo(2);
  }

  @Test
  void rejectionReleasesEvenWhenDatabaseAlsoFails() {
    var claim =
        new TaskClaim(new AttemptToken(UUID.randomUUID(), UUID.randomUUID(), 1), "key", "{}", null);
    when(repository.claimDueTasks(any(), anyInt(), anyLong())).thenReturn(List.of(claim));
    doThrow(new RejectedExecutionException()).when(executor).execute(any(Runnable.class));
    when(repository.rejectDispatchIfOwned(any())).thenThrow(new IllegalStateException("injected"));
    worker.poll();
    assertThat(worker.availablePermits()).isEqualTo(2);
  }

  @Test
  void fullCapacityStopsClaimsAndCleanupIsIdempotent() {
    var first =
        new TaskClaim(new AttemptToken(UUID.randomUUID(), UUID.randomUUID(), 1), "a", "{}", null);
    var second =
        new TaskClaim(new AttemptToken(UUID.randomUUID(), UUID.randomUUID(), 1), "b", "{}", null);
    when(repository.claimDueTasks(any(), anyInt(), anyLong())).thenReturn(List.of(first, second));
    List<Runnable> queued = new ArrayList<>();
    doAnswer(
            invocation -> {
              queued.add(invocation.getArgument(0));
              return null;
            })
        .when(executor)
        .execute(any(Runnable.class));
    worker.poll();
    worker.poll();
    verify(repository, times(1)).claimDueTasks(any(), anyInt(), anyLong());
    assertThat(worker.availablePermits()).isZero();
    assertThat(worker.maxReserved()).isEqualTo(2);
    queued.forEach(Runnable::run);
    queued.forEach(Runnable::run);
    assertThat(worker.availablePermits()).isEqualTo(2);
  }
}
