package com.sawsonh.opex.collector.infrastructure.github;

import java.time.Duration;

/** Waits; replaced in tests so backoff takes no real time. */
@FunctionalInterface
public interface Sleeper {
  void sleep(Duration duration) throws InterruptedException;
}
