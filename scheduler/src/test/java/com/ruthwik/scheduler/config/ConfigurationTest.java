package com.ruthwik.scheduler.config;

import static org.assertj.core.api.Assertions.*;

import com.ruthwik.scheduler.delivery.*;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ConfigurationTest {
  @Test
  void rejectsOverClaimAndUnsafeLeaseMargin() {
    assertThatThrownBy(
            () ->
                new WorkerProperties(
                    1,
                    2,
                    Duration.ofMillis(5),
                    Duration.ofSeconds(3),
                    Duration.ofSeconds(1),
                    Duration.ofMillis(200),
                    32,
                    Duration.ofSeconds(10)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new WorkerProperties(
                    8,
                    8,
                    Duration.ofMillis(5),
                    Duration.ofSeconds(1),
                    Duration.ofSeconds(1),
                    Duration.ofMillis(200),
                    32,
                    Duration.ofSeconds(10)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsInvalidRetryAndHttpBounds() {
    assertThatThrownBy(() -> new RetryProperties(11, Duration.ofMillis(500), Duration.ofSeconds(8)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new DeliveryProperties(
                    URI.create("file:///tmp/input"), Duration.ofMillis(500), Duration.ofSeconds(2)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new DeliveryProperties(
                    URI.create("http://localhost"), Duration.ofSeconds(3), Duration.ofSeconds(2)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
