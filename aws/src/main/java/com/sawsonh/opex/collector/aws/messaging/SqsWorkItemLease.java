package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import java.time.Duration;
import software.amazon.awssdk.services.sqs.SqsClient;

/** The collector queue's hold on one received message, by its receipt handle. */
public final class SqsWorkItemLease implements WorkItemLease {

  private final SqsClient sqs;
  private final String queueUrl;
  private final String receiptHandle;

  public SqsWorkItemLease(SqsClient sqs, String queueUrl, String receiptHandle) {
    this.sqs = sqs;
    this.queueUrl = queueUrl;
    this.receiptHandle = receiptHandle;
  }

  @Override
  public void setRetryDelay(Duration delay) {
    throw new UnsupportedOperationException("not implemented");
  }
}
