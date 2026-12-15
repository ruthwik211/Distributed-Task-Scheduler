package com.ruthwik.scheduler.delivery;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("scheduler.delivery")
public record DeliveryProperties(
    @DefaultValue("http://127.0.0.1:8081/internal/notifications") URI receiverUrl,
    @DefaultValue("500ms") Duration connectTimeout,
    @DefaultValue("2s") Duration requestTimeout) {
  public DeliveryProperties {
    if (receiverUrl == null
        || !java.util.Set.of("http", "https").contains(receiverUrl.getScheme())
        || receiverUrl.getHost() == null
        || receiverUrl.getUserInfo() != null)
      throw new IllegalArgumentException("Invalid fixed receiver URI");
    if (connectTimeout.toMillis() < 1
        || requestTimeout.compareTo(connectTimeout) < 0
        || requestTimeout.compareTo(Duration.ofSeconds(30)) > 0)
      throw new IllegalArgumentException("Invalid HTTP deadlines");
  }
}
