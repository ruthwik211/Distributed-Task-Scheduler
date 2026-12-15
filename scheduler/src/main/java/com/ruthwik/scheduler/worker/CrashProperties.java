package com.ruthwik.scheduler.worker;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("benchmark")
public record CrashProperties(
    @DefaultValue("") String crashKey,
    @DefaultValue("") String crashPoint,
    @DefaultValue("0") long crashDelayMs,
    @DefaultValue("") String holdKeyPrefix,
    @DefaultValue("") String holdPoint) {
  public CrashProperties {
    if (crashKey.length() > 200
        || crashDelayMs < 0
        || crashDelayMs > 30000
        || !java.util.Set.of("", "before-send", "after-success").contains(crashPoint)
        || holdKeyPrefix.length() > 100
        || !java.util.Set.of("", "before-send", "after-success").contains(holdPoint)) {
      throw new IllegalArgumentException("Invalid benchmark crash configuration");
    }
  }
}
