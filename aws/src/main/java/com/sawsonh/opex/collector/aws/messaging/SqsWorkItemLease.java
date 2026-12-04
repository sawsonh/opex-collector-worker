package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import java.time.Duration;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;

/** The collector queue's hold on one received message, by its receipt handle. */
public final class SqsWorkItemLease implements WorkItemLease {

  private static final long MAX_SECONDS = Duration.ofHours(12).toSeconds();

  private final SqsClient sqs;
  private final String queueUrl;
  private final String receiptHandle;

  public SqsWorkItemLease(SqsClient sqs, String queueUrl, String receiptHandle) {
    this.sqs = sqs;
    this.queueUrl = queueUrl;
    this.receiptHandle = receiptHandle;
  }

  // @spec AWS-LEASE-001
  @Override
  public void setRetryDelay(Duration delay) {
    long roundedUp = delay.plusSeconds(1).minusNanos(1).toSeconds();
    sqs.changeMessageVisibility(
        ChangeMessageVisibilityRequest.builder()
            .queueUrl(queueUrl)
            .receiptHandle(receiptHandle)
            .visibilityTimeout((int) Math.max(0, Math.min(roundedUp, MAX_SECONDS)))
            .build());
  }
}
