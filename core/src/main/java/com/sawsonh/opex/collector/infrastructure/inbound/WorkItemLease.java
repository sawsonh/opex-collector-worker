package com.sawsonh.opex.collector.infrastructure.inbound;

import java.time.Duration;

/** The queue's hold on one received message. */
public interface WorkItemLease {

  /** Makes the message reappear after {@code delay}. */
  void setRetryDelay(Duration delay);
}
