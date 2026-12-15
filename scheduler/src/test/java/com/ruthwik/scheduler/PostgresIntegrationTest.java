package com.ruthwik.scheduler;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruthwik.scheduler.delivery.DeliveryResult;
import com.ruthwik.scheduler.task.api.*;
import com.ruthwik.scheduler.task.domain.*;
import com.ruthwik.scheduler.task.persistence.TaskStateRepository;
import com.ruthwik.scheduler.task.service.TaskService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(properties = {"spring.main.web-application-type=none"})
@Testcontainers(disabledWithoutDocker = true)
class PostgresIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry p) {
    p.add("spring.datasource.url", postgres::getJdbcUrl);
    p.add("spring.datasource.username", postgres::getUsername);
    p.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired TaskService tasks;
  @Autowired TaskStateRepository states;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;

  UUID submit(String key, Instant due, int budget) {
    return tasks
        .submitTask(
            new SubmitTaskRequest(
                key, mapper.createObjectNode().put("message", "test"), due, budget, null))
        .id();
  }

  @BeforeEach
  void isolate() {
    // Only the ephemeral Testcontainers database. No owner database credentials are accepted by
    // this test.
    jdbc.execute("DELETE FROM scheduler.task_attempts");
    jdbc.execute("DELETE FROM scheduler.tasks");
  }

  @Test
  void futureEligibilityAndCancellation() {
    UUID id = submit(UUID.randomUUID().toString(), Instant.now().plusSeconds(60), 5);
    assertThat(states.claimDueTasks(UUID.randomUUID(), 8, 3000)).isEmpty();
    tasks.cancelTask(id);
    tasks.cancelTask(id);
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.CANCELLED);
  }

  @Test
  void parallelSubmissionAndConflict() throws Exception {
    String key = UUID.randomUUID().toString();
    var barrier = new CyclicBarrier(20);
    try (var pool = Executors.newFixedThreadPool(20)) {
      var futures = new ArrayList<Future<UUID>>();
      for (int i = 0; i < 20; i++)
        futures.add(
            pool.submit(
                () -> {
                  barrier.await(5, TimeUnit.SECONDS);
                  return submit(key, null, 5);
                }));
      Set<UUID> ids = new HashSet<>();
      for (var future : futures) ids.add(future.get(10, TimeUnit.SECONDS));
      assertThat(ids).hasSize(1);
    }
    assertThatThrownBy(() -> submit(key, null, 4))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }

  @Test
  void simultaneousClaimsAreDisjointAndHistoryAtomic() throws Exception {
    for (int i = 0; i < 100; i++) submit(UUID.randomUUID().toString(), null, 5);
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<List<TaskClaim>> claim =
          () -> {
            barrier.await();
            return states.claimDueTasks(UUID.randomUUID(), 60, 3000);
          };
      var first = pool.submit(claim);
      var second = pool.submit(claim);
      var all = new ArrayList<>(first.get(10, TimeUnit.SECONDS));
      all.addAll(second.get(10, TimeUnit.SECONDS));
      assertThat(all).hasSize(100);
      assertThat(all.stream().map(c -> c.token().taskId()).distinct().count()).isEqualTo(100);
      assertThat(jdbc.queryForObject("SELECT count(*) FROM scheduler.task_attempts", Integer.class))
          .isEqualTo(100);
    }
  }

  @Test
  void recoveryRejectsAllStaleOperations() {
    UUID id = submit(UUID.randomUUID().toString(), null, 5);
    var old = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    jdbc.update(
        "UPDATE scheduler.tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    assertThat(states.renewActiveLease(old, 3000)).isFalse();
    assertThat(states.recoverExpiredAttempts(32)).isEqualTo(1);
    var next = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    assertThat(next.attemptNumber()).isEqualTo(2);
    assertThat(states.recordAttemptStarted(old)).isFalse();
    assertThat(states.renewActiveLease(old, 3000)).isFalse();
    assertThat(states.completeIfOwned(old, DeliveryResult.status(200))).isFalse();
    assertThat(states.rejectDispatchIfOwned(old)).isFalse();
    assertThat(states.recordAttemptStarted(next)).isTrue();
    assertThat(states.completeIfOwned(next, DeliveryResult.status(201))).isTrue();
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.SUCCEEDED);
  }

  @Test
  void retryAndFinalExpiryRespectBudget() {
    UUID id = submit(UUID.randomUUID().toString(), null, 2);
    var first = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    assertThat(states.recordAttemptStarted(first)).isTrue();
    assertThat(states.completeIfOwned(first, DeliveryResult.status(500))).isTrue();
    assertThat(states.claimDueTasks(UUID.randomUUID(), 1, 3000)).isEmpty();
    jdbc.update("UPDATE scheduler.tasks SET available_at=clock_timestamp() WHERE id=?", id);
    states.claimDueTasks(UUID.randomUUID(), 1, 3000);
    jdbc.update(
        "UPDATE scheduler.tasks SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",
        id);
    assertThat(states.recoverExpiredAttempts(32)).isEqualTo(1);
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.FAILED);
    assertThat(tasks.findAttemptHistory(id)).hasSize(2);
  }

  @Test
  void historyFailureRollsBackParentTransition() {
    UUID id = submit(UUID.randomUUID().toString(), null, 5);
    var token = states.claimDueTasks(UUID.randomUUID(), 1, 3000).getFirst().token();
    assertThat(states.recordAttemptStarted(token)).isTrue();
    jdbc.update("DELETE FROM scheduler.task_attempts WHERE task_id=?", id);
    assertThatThrownBy(() -> states.completeIfOwned(token, DeliveryResult.status(200)))
        .hasRootCauseInstanceOf(IllegalStateException.class);
    assertThat(tasks.findTask(id).status()).isEqualTo(TaskStatus.RUNNING);
  }

}
