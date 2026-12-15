package com.ruthwik.scheduler.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("scheduler.worker")
public record WorkerProperties(
    @DefaultValue("8") int concurrency,
    @DefaultValue("8") int batchSize,
    @DefaultValue("5ms") Duration pollInterval,
    @DefaultValue("3s") Duration leaseDuration,
    @DefaultValue("1s") Duration heartbeatInterval,
    @DefaultValue("200ms") Duration recoveryInterval,
    @DefaultValue("32") int recoveryBatchSize,
    @DefaultValue("10s") Duration shutdownTimeout) {
  public WorkerProperties {
    if (concurrency < 1
        || concurrency > 128
        || batchSize < 1
        || batchSize > concurrency
        || recoveryBatchSize < 1
        || recoveryBatchSize > 128) throw new IllegalArgumentException("Invalid worker capacity");
    for (var duration :
        new Duration[] {
          pollInterval, leaseDuration, heartbeatInterval, recoveryInterval, shutdownTimeout
        })
      if (duration == null
          || duration.toMillis() < 1
          || duration.compareTo(Duration.ofMinutes(5)) > 0)
        throw new IllegalArgumentException("Invalid worker duration");
    if (leaseDuration.compareTo(heartbeatInterval.multipliedBy(2)) < 0)
      throw new IllegalArgumentException("Lease must be at least twice heartbeat interval");
  }
}
