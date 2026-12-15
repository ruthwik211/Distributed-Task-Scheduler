package com.ruthwik.receiver.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruthwik.common.CanonicalJson;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NotificationController {
  private final NotificationService service;
  private final BenchmarkProperties benchmark;
  private final AtomicInteger calls = new AtomicInteger();

  public NotificationController(
      NotificationService service, ObjectProvider<BenchmarkProperties> properties) {
    this.service = service;
    this.benchmark = properties.getIfAvailable();
  }

  @PostMapping("/internal/notifications")
  public ResponseEntity<Void> accept(
      @RequestHeader("Idempotency-Key") String key, @RequestBody JsonNode payload)
      throws InterruptedException {
    CanonicalJson.validateKey(key);
    CanonicalJson.payload(payload);
    boolean selected = benchmark != null && key.equals(benchmark.failureKey());
    int call = selected ? calls.incrementAndGet() : 0;
    if (selected && (benchmark.permanentFailure() || call <= benchmark.failFirst())) {
      boolean permanent = benchmark.permanentFailure();
      service.auditFailure(key, permanent ? "PERMANENT_FAILURE" : "RETRYABLE_FAILURE");
      return ResponseEntity.status(permanent ? 400 : 500).build();
    }
    var outcome = service.accept(key, payload);
    // Both controlled delays happen after the independent effect/audit transaction commits.
    if (benchmark != null) {
      long delay = benchmark.receiverDelayMs();
      if (selected && call == 1) delay += benchmark.firstResponseDelayMs();
      if (delay > 0) Thread.sleep(delay);
    }
    return ResponseEntity.status(
            switch (outcome) {
              case CREATED -> 201;
              case DUPLICATE -> 200;
              case CONFLICT -> 409;
            })
        .build();
  }
}
