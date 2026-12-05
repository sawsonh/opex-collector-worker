package com.sawsonh.opex.collector.infrastructure.inbound;

import java.time.Duration;

/**
 * Retry delays: {@code base × 2^(attempt − 1)}, capped at {@code maxDelay}; zero from {@code
 * maxAttempts}.
 */
public record RetryPolicy(Duration baseDelay, Duration maxDelay, int maxAttempts) {

  // @spec INB-RTY-001, INB-RTY-002
  public Duration delayFor(int attempt) {
    if (attempt >= maxAttempts) {
      return Duration.ZERO;
    }
    Duration delay = baseDelay.multipliedBy(1L << (attempt - 1));
    return delay.compareTo(maxDelay) > 0 ? maxDelay : delay;
  }
}
