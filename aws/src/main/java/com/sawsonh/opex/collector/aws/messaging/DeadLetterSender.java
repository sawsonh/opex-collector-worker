package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;

/** Sends a rejected message's body, unchanged, to the dead-letter queue with its reason. */
public interface DeadLetterSender {

  /** Throws on any failure to send. */
  void send(String body, String sourceMessageId, WorkItemOutcome.Rejected rejection);
}
