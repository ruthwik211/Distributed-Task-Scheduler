package com.ruthwik.receiver;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruthwik.receiver.notification.NotificationService;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(properties = "spring.main.web-application-type=none")
@Testcontainers(disabledWithoutDocker = true)
class ReceiverIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry p) {
    p.add("spring.datasource.url", postgres::getJdbcUrl);
    p.add("spring.datasource.username", postgres::getUsername);
    p.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired NotificationService service;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;

  @Test
  void parallelReceiverDeduplicatesAndConflictAuditCommits() throws Exception {
    String key = UUID.randomUUID().toString();
    var barrier = new CyclicBarrier(10);
    var payload = mapper.createObjectNode().put("message", "test");
    try (var pool = Executors.newFixedThreadPool(10)) {
      List<Future<NotificationService.Outcome>> calls = new ArrayList<>();
      for (int i = 0; i < 10; i++)
        calls.add(
            pool.submit(
                () -> {
                  barrier.await();
                  return service.accept(key, payload);
                }));
      List<NotificationService.Outcome> outcomes = new ArrayList<>();
      for (var call : calls) outcomes.add(call.get(10, TimeUnit.SECONDS));
      assertThat(outcomes.stream().filter(o -> o == NotificationService.Outcome.CREATED).count())
          .isEqualTo(1);
    }
    assertThat(service.accept(key, mapper.createObjectNode().put("message", "different")))
        .isEqualTo(NotificationService.Outcome.CONFLICT);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM receiver.notification_inbox WHERE idempotency_key=?",
                Integer.class,
                key))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM receiver.delivery_events WHERE idempotency_key=?",
                Integer.class,
                key))
        .isEqualTo(11);
  }
}
