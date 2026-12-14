package com.sawsonh.opex.collector.infrastructure.github;

import com.sawsonh.opex.collector.application.port.out.SourceRateLimitedException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

/** One work item's rate-limit state: how long it may still wait, and what GitHub last reported. */
// @spec GHI-RL-001, GHI-RL-002, GHI-RL-003, GHI-RL-004
final class RateLimitBudget {

  private static final Duration MAX_WAIT = Duration.ofSeconds(10);

  private final Map<Operation, Integer> lastCosts = new EnumMap<>(Operation.class);
  private Duration waitLeft = MAX_WAIT;
  private Duration nextBackoff = Duration.ofSeconds(1);
  private Integer remaining;

  /** Fails if the points GitHub has left can't cover the next request. */
  void requireCover(Operation operation) {
    if (remaining != null && remaining < lastCosts.getOrDefault(operation, 1)) {
      throw new SourceRateLimitedException("GitHub's remaining rate limit is too low", null);
    }
  }

  void reported(Operation operation, int cost, int remaining) {
    lastCosts.put(operation, cost);
    this.remaining = remaining;
  }

  /**
   * How long to wait before retrying; fails if that, or the limit's reset, is beyond the budget.
   *
   * @param retryAfter what GitHub asked for, or null
   * @param resetIn when the exhausted limit resets, or null
   */
  Duration nextWait(Duration retryAfter, Duration resetIn) {
    Duration wait = retryAfter != null ? retryAfter : nextBackoff;
    if (wait.compareTo(waitLeft) > 0 || (resetIn != null && resetIn.compareTo(waitLeft) > 0)) {
      throw new SourceRateLimitedException("GitHub's rate limit outlasts the waiting budget", null);
    }
    waitLeft = waitLeft.minus(wait);
    nextBackoff = nextBackoff.multipliedBy(2);
    return wait;
  }
}
