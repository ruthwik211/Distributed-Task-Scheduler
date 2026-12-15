package com.ruthwik.scheduler.worker;

import com.ruthwik.scheduler.config.WorkerProperties;
import com.ruthwik.scheduler.delivery.DeliveryProperties;
import com.ruthwik.scheduler.delivery.WebhookClient;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@Profile("worker")
@EnableConfigurationProperties({WorkerProperties.class, DeliveryProperties.class})
public class WorkerConfiguration {
  @Bean
  public ThreadPoolTaskExecutor taskExecutor(WorkerProperties properties) {
    var executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(properties.concurrency());
    executor.setMaxPoolSize(properties.concurrency());
    executor.setQueueCapacity(properties.concurrency());
    executor.setThreadNamePrefix("task-executor-");
    executor.setPrestartAllCoreThreads(true);
    executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds((int) properties.shutdownTimeout().toSeconds());
    return executor;
  }

  @Bean(destroyMethod = "shutdownNow")
  public ScheduledExecutorService pollScheduler() {
    return Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().name("task-poller-", 0).factory());
  }

  @Bean(destroyMethod = "shutdownNow")
  public ScheduledExecutorService heartbeatScheduler() {
    return Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().name("task-heartbeat-", 0).factory());
  }

  @Bean(destroyMethod = "shutdownNow")
  public ScheduledExecutorService recoveryScheduler() {
    return Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().name("task-recovery-", 0).factory());
  }

  @Bean(destroyMethod = "close")
  public WebhookClient webhookClient(DeliveryProperties properties) {
    return new WebhookClient(properties);
  }
}
