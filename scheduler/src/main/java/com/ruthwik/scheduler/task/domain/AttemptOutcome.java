package com.ruthwik.scheduler.task.domain;

public enum AttemptOutcome {
  CLAIMED,
  STARTED,
  SUCCEEDED,
  RETRYABLE_FAILURE,
  PERMANENT_FAILURE,
  LEASE_EXPIRED,
  DISPATCH_REJECTED
}
