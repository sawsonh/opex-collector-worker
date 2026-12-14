package com.sawsonh.opex.collector.application.port.in;

/** Publishes the day's ingest work items. */
public interface FanOutUseCase {

  /**
   * Runs one fan-out; throws {@link FanOutFailedException} when it published nothing because of
   * failures.
   */
  void run();
}
