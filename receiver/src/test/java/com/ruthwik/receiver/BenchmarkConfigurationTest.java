package com.ruthwik.receiver;

import static org.assertj.core.api.Assertions.assertThat;

import com.ruthwik.receiver.notification.BenchmarkConfiguration;
import com.ruthwik.receiver.notification.BenchmarkProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class BenchmarkConfigurationTest {
  private final ApplicationContextRunner context =
      new ApplicationContextRunner().withUserConfiguration(BenchmarkConfiguration.class);

  @Test
  void invalidDelayFailsStartupBeforeAnyNotificationCanCommit() {
    context
        .withPropertyValues("spring.profiles.active=benchmark", "benchmark.receiver-delay-ms=30001")
        .run(application -> assertThat(application).hasFailed());
  }

  @Test
  void benchmarkConfigurationIsAbsentFromNormalRuntime() {
    context
        .withPropertyValues("benchmark.receiver-delay-ms=30001")
        .run(application -> assertThat(application).doesNotHaveBean(BenchmarkProperties.class));
  }
}
