package com.sawsonh.opex.collector.infrastructure.inbound;

import java.time.Duration;

/**
 * Retry delays: {@code base × 2^(attempt − 1)}, capped at {@code maxDelay}; zero from {@code
 * maxAttempts}.
 */
public record RetryPolicy(Duration baseDelay, Duration maxDelay, int maxAttempts) {

  public Duration delayFor(int attempt) {
    throw new UnsupportedOperationException("not implemented");
  }
}
