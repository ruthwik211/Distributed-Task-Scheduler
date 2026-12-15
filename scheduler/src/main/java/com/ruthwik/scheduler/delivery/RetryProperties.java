package com.ruthwik.scheduler.delivery;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("scheduler.retry")
public record RetryProperties(
    @DefaultValue("5") int maxAttempts,
    @DefaultValue("500ms") Duration initialDelay,
    @DefaultValue("8s") Duration maxDelay) {
  public RetryProperties {
    if (maxAttempts < 1
        || maxAttempts > 10
        || initialDelay.toMillis() < 1
        || maxDelay.compareTo(initialDelay) < 0
        || maxDelay.compareTo(Duration.ofMinutes(5)) > 0)
      throw new IllegalArgumentException("Invalid retry policy bounds");
  }
}
