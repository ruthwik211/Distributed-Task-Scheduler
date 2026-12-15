package com.ruthwik.receiver.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("benchmark")
public record BenchmarkProperties(
    @DefaultValue("") String failureKey,
    @DefaultValue("0") int failFirst,
    @DefaultValue("false") boolean permanentFailure,
    @DefaultValue("0") long receiverDelayMs,
    @DefaultValue("0") long firstResponseDelayMs) {
  public BenchmarkProperties {
    if (failureKey.length() > 200
        || failFirst < 0
        || failFirst > 10
        || receiverDelayMs < 0
        || receiverDelayMs > 30000
        || firstResponseDelayMs < 0
        || firstResponseDelayMs > 30000
        || receiverDelayMs + firstResponseDelayMs > 30000) {
      throw new IllegalArgumentException("Invalid benchmark fault or delay configuration");
    }
  }
}
