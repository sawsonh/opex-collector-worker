package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Sends rejected messages to the collector dead-letter queue with {@code opex-*} attributes. */
public final class SqsDeadLetterSender implements DeadLetterSender {

  private final SqsClient sqs;
  private final String deadLetterQueueUrl;

  public SqsDeadLetterSender(SqsClient sqs, String deadLetterQueueUrl) {
    this.sqs = sqs;
    this.deadLetterQueueUrl = deadLetterQueueUrl;
  }

  @Override
  public void send(String body, String sourceMessageId, WorkItemOutcome.Rejected rejection) {
    throw new UnsupportedOperationException("not implemented");
  }
}
