package com.ruthwik.scheduler.delivery;

public record DeliveryResult(boolean success, boolean retryable, Integer httpStatus, String error) {
  public static DeliveryResult status(int status) {
    return new DeliveryResult(
        status >= 200 && status < 300,
        status == 408 || status == 429 || status >= 500,
        status,
        status >= 200 && status < 300 ? null : "HTTP " + status);
  }

  public static DeliveryResult networkFailure() {
    return new DeliveryResult(false, true, null, "Network failure; receiver effect may exist");
  }
}
