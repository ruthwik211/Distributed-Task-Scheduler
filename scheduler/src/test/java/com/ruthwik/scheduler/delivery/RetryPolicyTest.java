package com.ruthwik.scheduler.delivery;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RetryPolicyTest {
  @Test
  void boundedExponentialPolicy() {
    var policy =
        new RetryPolicy(
            new RetryProperties(
                5, java.time.Duration.ofMillis(500), java.time.Duration.ofSeconds(8)));
    assertThat(
            java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToLong(i -> policy.delay(i).toMillis())
                .toArray())
        .containsExactly(500, 1000, 2000, 4000, 8000, 8000, 8000, 8000, 8000, 8000);
    assertThatThrownBy(() -> policy.delay(Integer.MAX_VALUE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void responseClassification() {
    for (int status : new int[] {200, 201, 204})
      assertThat(DeliveryResult.status(status).success()).isTrue();
    for (int status : new int[] {408, 429, 500, 503})
      assertThat(DeliveryResult.status(status).retryable()).isTrue();
    for (int status : new int[] {301, 400, 401, 409}) {
      assertThat(DeliveryResult.status(status).retryable()).isFalse();
      assertThat(DeliveryResult.status(status).success()).isFalse();
    }
  }
}
