package com.ruthwik.scheduler;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruthwik.scheduler.delivery.DeliveryResult;
import com.ruthwik.scheduler.task.api.SubmitTaskRequest;
import com.ruthwik.scheduler.task.domain.TaskStatus;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import com.ruthwik.scheduler.task.service.TaskService;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Explicit opt-in only. Stop workers and ensure no unrelated pending backlog first. Adds unique
 * test records; never deletes rows, drops schemas or resets the database.
 */
@SpringBootTest(properties = "spring.main.web-application-type=none")
@EnabledIfEnvironmentVariable(named = "RUN_EXISTING_DB_TESTS", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExistingDatabaseTest {
  @Autowired TaskService tasks;
  @Autowired TaskStateRepository states;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired PlatformTransactionManager manager;

  UUID submit(int budget) {
    String key = "integration-" + UUID.randomUUID();
    return tasks
        .submitTask(
            new SubmitTaskRequest(
                key, mapper.createObjectNode().put("test", true), null, budget, key))
        .id();
  }

  @BeforeEach
  void requireQuiescentDatabase() {
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM scheduler.tasks WHERE status IN ('PENDING','RUNNING')",
                Integer.class))
        .as("Stop workers and finish existing backlog before this opt-in suite")
        .isZero();
  }

  @Test
  @Order(1)
  void claimHistoryRollbackIsAtomicAndJpaJdbcShareTransaction() {
    UUID id = submit(5);
    var transaction = new TransactionTemplate(manager);
    transaction.executeWithoutResult(
        status -> {
          assertThat(states.claimDueTasks(UUID.randomUUID(), 1, 3000)).hasSize(1);
          assertThat(
                  jdbc.queryForObject(
                      "SELECT count(*) FROM scheduler.task_attempts WHERE task_id=?",
                      Integer.class,
                      id))
              .isEqualTo(1);
          status.setRollbackOnly();
        });
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.PENDING);
    assertThat(tasks.findAttemptHistory(id)).isEmpty();
    tasks.cancelTask(id);
  }

  @Test
  @Order(2)
  void skipLockedDoesNotWaitForHeldCandidate() throws Exception {
    UUID locked = submit(5), free = submit(5);
    var acquired = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var pool = Executors.newSingleThreadExecutor()) {
      var locker =
          pool.submit(
              () ->
                  new TransactionTemplate(manager)
                      .executeWithoutResult(
                          status -> {
                            jdbc.queryForList(
                                "SELECT id FROM scheduler.tasks WHERE id=? FOR UPDATE", locked);
                            acquired.countDown();
                            try {
                              assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                            } catch (InterruptedException e) {
                              Thread.currentThread().interrupt();
                              throw new IllegalStateException(e);
                            }
                            status.setRollbackOnly();
                          }));
      assertThat(acquired.await(5, TimeUnit.SECONDS)).isTrue();
      try {
        var claims = states.claimDueTasks(UUID.randomUUID(), 2, 3000);
        assertThat(claims).hasSize(1);
        assertThat(claims.getFirst().token().taskId()).isEqualTo(free);
        assertThat(states.recordAttemptStarted(claims.getFirst().token())).isTrue();
        states.completeIfOwned(claims.getFirst().token(), DeliveryResult.status(400));
      } finally {
        release.countDown();
      }
      locker.get(5, TimeUnit.SECONDS);
    }
    tasks.cancelTask(locked);
  }

  @Test
  @Order(3)
  void expiredGenerationCannotStartRenewOrCompleteNewOwner() {
    UUID id = submit(5);
    var old = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    jdbc.update(
        "UPDATE scheduler.tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    assertThat(states.renewActiveLease(old, 3000)).isFalse();
    assertThat(states.recoverExpiredAttempts(32)).isEqualTo(1);
    var current = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    assertThat(current.attemptNumber()).isEqualTo(2);
    assertThat(states.recordAttemptStarted(old)).isFalse();
    assertThat(states.renewActiveLease(old, 3000)).isFalse();
    assertThat(states.completeIfOwned(old, DeliveryResult.status(200))).isFalse();
    assertThat(states.completeIfOwned(old, DeliveryResult.status(500))).isFalse();
    assertThat(states.rejectDispatchIfOwned(old)).isFalse();
    assertThat(states.recordAttemptStarted(current)).isTrue();
    states.completeIfOwned(current, DeliveryResult.status(400));
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.FAILED);
    assertThat(tasks.findAttemptHistory(id)).hasSize(2);
  }

  @Test
  @Order(4)
  void completionHistoryErrorRollsBackWithoutDamagingHistory() {
    UUID id = submit(1);
    var token = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    // Completion before STARTED must roll the task mutation back; no corruption injection needed.
    assertThatThrownBy(() -> states.completeIfOwned(token, DeliveryResult.status(200)))
        .hasRootCauseInstanceOf(IllegalStateException.class);
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.RUNNING);
    assertThat(tasks.findAttemptHistory(id).getFirst().finishedAt()).isNull();
    jdbc.update(
        "UPDATE scheduler.tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    assertThat(states.recoverExpiredAttempts(32)).isEqualTo(1);
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.FAILED);
  }

  @Test
  @Order(5)
  void parallelClaimersHaveDisjointGenerations() throws Exception {
    for (int i = 0; i < 100; i++) submit(1);
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<java.util.List<com.ruthwik.scheduler.task.domain.TaskClaim>> claim =
          () -> {
            barrier.await();
            return states.claimDueTasks(UUID.randomUUID(), 60, 30000);
          };
      var a = pool.submit(claim);
      var b = pool.submit(claim);
      var claims = new ArrayList<>(a.get(10, TimeUnit.SECONDS));
      claims.addAll(b.get(10, TimeUnit.SECONDS));
      assertThat(claims).hasSize(100);
      assertThat(claims.stream().map(c -> c.token().taskId()).distinct().count()).isEqualTo(100);
      for (var c : claims) {
        assertThat(states.recordAttemptStarted(c.token())).isTrue();
        states.completeIfOwned(c.token(), DeliveryResult.status(400));
      }
    }
  }

  @Test
  @Order(6)
  void batchedHeartbeatSkipsContendedTaskAndNeverRevivesExpiredLease() throws Exception {
    UUID held = submit(1), free = submit(1);
    var claims = states.claimDueTasks(UUID.randomUUID(), 2, 30000);
    var heldToken =
        claims.stream()
            .filter(c -> c.token().taskId().equals(held))
            .findFirst()
            .orElseThrow()
            .token();
    var freeToken =
        claims.stream()
            .filter(c -> c.token().taskId().equals(free))
            .findFirst()
            .orElseThrow()
            .token();
    var acquired = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var pool = Executors.newSingleThreadExecutor()) {
      var locker =
          pool.submit(
              () ->
                  new TransactionTemplate(manager)
                      .executeWithoutResult(
                          status -> {
                            jdbc.queryForList(
                                "SELECT id FROM scheduler.tasks WHERE id=? FOR UPDATE", held);
                            acquired.countDown();
                            try {
                              if (!release.await(5, TimeUnit.SECONDS))
                                throw new IllegalStateException("lock release timeout");
                            } catch (InterruptedException error) {
                              Thread.currentThread().interrupt();
                              throw new IllegalStateException(error);
                            }
                          }));
      assertThat(acquired.await(2, TimeUnit.SECONDS)).isTrue();
      try {
        assertThat(states.renewActiveLeases(List.of(heldToken, freeToken), 30000))
            .containsExactly(freeToken);
      } finally {
        release.countDown();
      }
      locker.get(5, TimeUnit.SECONDS);
    }
    jdbc.update(
        "UPDATE scheduler.tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        free);
    assertThat(states.renewActiveLeases(List.of(heldToken, freeToken), 30000))
        .containsExactly(heldToken);
    assertThat(states.recoverExpiredAttempts(32)).isEqualTo(1);
    assertThat(states.recordAttemptStarted(heldToken)).isTrue();
    states.completeIfOwned(heldToken, DeliveryResult.status(400));
    assertThat(states.renewActiveLeases(List.of(heldToken, freeToken), 30000)).isEmpty();
  }
}
