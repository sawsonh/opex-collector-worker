package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

/** Sends rejected messages to the collector dead-letter queue with {@code opex-*} attributes. */
public final class SqsDeadLetterSender implements DeadLetterSender {

  private final SqsClient sqs;
  private final String deadLetterQueueUrl;

  public SqsDeadLetterSender(SqsClient sqs, String deadLetterQueueUrl) {
    this.sqs = sqs;
    this.deadLetterQueueUrl = deadLetterQueueUrl;
  }

  // @spec AWS-WI-005
  @Override
  public void send(String body, String sourceMessageId, WorkItemOutcome.Rejected rejection) {
    Map<String, MessageAttributeValue> attributes = new HashMap<>();
    attributes.put("opex-rejection-reason", string(rejection.category().name()));
    attributes.put("opex-source-message-id", string(sourceMessageId));
    if (rejection.detail() != null) {
      attributes.put("opex-rejection-detail", string(rejection.detail()));
    }
    if (rejection.correlationId() != null) {
      attributes.put("opex-correlation-id", string(rejection.correlationId().toString()));
    }
    sqs.sendMessage(
        SendMessageRequest.builder()
            .queueUrl(deadLetterQueueUrl)
            .messageBody(body)
            .messageAttributes(attributes)
            .build());
  }

  private static MessageAttributeValue string(String value) {
    return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
  }
}
