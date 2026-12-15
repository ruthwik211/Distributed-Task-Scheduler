package com.ruthwik.scheduler.delivery;

import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.context.properties.EnableConfigurationProperties(RetryProperties.class)
public class RetryPolicy {
  private final RetryProperties properties;

  public RetryPolicy(RetryProperties properties) {
    this.properties = properties;
  }

  public Duration delay(int attempt) {
    if (attempt < 1 || attempt > 10) throw new IllegalArgumentException("Invalid attempt");
    long delay = properties.initialDelay().toMillis(), cap = properties.maxDelay().toMillis();
    for (int i = 1; i < attempt && delay < cap; i++) delay = delay > cap / 2 ? cap : delay * 2;
    return Duration.ofMillis(delay);
  }
}
