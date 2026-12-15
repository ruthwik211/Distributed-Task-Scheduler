package com.ruthwik.scheduler.delivery;

import com.ruthwik.scheduler.task.domain.TaskClaim;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class WebhookClient implements AutoCloseable {
  private final HttpClient client;
  private final DeliveryProperties properties;

  public WebhookClient(DeliveryProperties properties) {
    this.properties = properties;
    client =
        HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  public DeliveryResult deliver(TaskClaim claim) {
    var request =
        HttpRequest.newBuilder(properties.receiverUrl())
            .timeout(properties.requestTimeout())
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", claim.idempotencyKey())
            .POST(HttpRequest.BodyPublishers.ofString(claim.payload()))
            .build();
    var pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
    try {
      return DeliveryResult.status(
          pending.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS).statusCode());
    } catch (InterruptedException e) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      return DeliveryResult.networkFailure();
    } catch (ExecutionException | TimeoutException e) {
      pending.cancel(true);
      return DeliveryResult.networkFailure();
    }
  }

  @Override
  public void close() {
    client.shutdownNow();
  }
}
