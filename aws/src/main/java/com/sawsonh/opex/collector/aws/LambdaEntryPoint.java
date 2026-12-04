package com.sawsonh.opex.collector.aws;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sawsonh.opex.collector.aws.messaging.DeadLetterSender;
import com.sawsonh.opex.collector.infrastructure.inbound.HealthCheckFailedException;
import com.sawsonh.opex.collector.infrastructure.inbound.HealthReport;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemDelivery;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Lambda handler: recognises an SQS event, {@code {"mode": "fan-out"}} or {@code {"mode":
 * "health-check"}} and calls the dispatcher.
 */
public final class LambdaEntryPoint implements RequestStreamHandler {

  private static final Logger LOG = LoggerFactory.getLogger(LambdaEntryPoint.class);
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

  private final InboundDispatcher dispatcher;
  private final DeadLetterSender deadLetters;
  private final Function<String, WorkItemLease> leases;

  /** Used by Lambda; the graph is built once per execution environment, during initialisation. */
  public LambdaEntryPoint() {
    this(Graph.WIRING.dispatcher(), Graph.WIRING.deadLetters(), Graph.WIRING.leases());
  }

  LambdaEntryPoint(
      InboundDispatcher dispatcher,
      DeadLetterSender deadLetters,
      Function<String, WorkItemLease> leases) {
    this.dispatcher = dispatcher;
    this.deadLetters = deadLetters;
    this.leases = leases;
  }

  // @spec AWS-EP-001, AWS-EP-002, AWS-EP-003, AWS-EP-004, AWS-EP-005
  @Override
  public void handleRequest(InputStream input, OutputStream output, Context context)
      throws IOException {
    JsonNode event = read(input);
    Object response;
    if (isSqsEvent(event)) {
      logInvocation(context, "sqs");
      response = workItems(event.get("Records"));
    } else if (isMode(event, "fan-out")) {
      logInvocation(context, "fan-out");
      response = fanOut();
    } else if (isMode(event, "health-check")) {
      logInvocation(context, "health-check");
      response = healthCheck();
    } else {
      LOG.error("Unrecognised input, request {}", context.getAwsRequestId());
      throw new IllegalArgumentException("Unrecognised input");
    }
    JSON.writeValue(output, response);
  }

  /** The input as JSON, or null if it isn't JSON; the parser's error could quote it. */
  private static JsonNode read(InputStream input) throws IOException {
    try {
      return JSON.readTree(input);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static boolean isSqsEvent(JsonNode event) {
    if (event == null || !event.path("Records").isArray() || event.get("Records").isEmpty()) {
      return false;
    }
    for (JsonNode item : event.get("Records")) {
      if (!"aws:sqs".equals(item.path("eventSource").textValue())) {
        return false;
      }
    }
    return true;
  }

  private static boolean isMode(JsonNode event, String mode) {
    return event != null && event.size() == 1 && mode.equals(event.path("mode").textValue());
  }

  private static void logInvocation(Context context, String kind) {
    LOG.info("Request {}: {}", context.getAwsRequestId(), kind);
  }

  // @spec AWS-FO-001
  private Map<String, String> fanOut() {
    dispatcher.scheduleTick();
    return Map.of("status", "done");
  }

  // @spec AWS-HC-001
  private HealthReport healthCheck() {
    try {
      return dispatcher.healthCheck();
    } catch (HealthCheckFailedException e) {
      // Lambda reports the whole cause chain, so only the reason code goes on.
      throw new HealthCheckFailedException(e.getMessage(), null);
    }
  }

  // @spec AWS-WI-001, AWS-WI-007
  private BatchResponse workItems(JsonNode records) {
    List<BatchItemFailure> failures = new ArrayList<>();
    SqsRecord first = SqsRecord.from(records.get(0));
    if (!handled(first)) {
      failures.add(new BatchItemFailure(first.messageId()));
    }
    if (records.size() > 1) {
      LOG.warn("Received {} records, expected 1; only the first was handled", records.size());
      for (int i = 1; i < records.size(); i++) {
        failures.add(new BatchItemFailure(SqsRecord.from(records.get(i)).messageId()));
      }
    }
    return new BatchResponse(failures);
  }

  /** Whether the message is finished with, so the queue can delete it. */
  // @spec AWS-WI-002, AWS-WI-003, AWS-WI-004, AWS-WI-005, AWS-WI-006
  private boolean handled(SqsRecord message) {
    try {
      WorkItemOutcome outcome =
          dispatcher.workItem(
              new WorkItemDelivery(
                  message.body(),
                  message.messageId(),
                  message.attempt(),
                  leases.apply(message.receiptHandle())));
      if (outcome instanceof WorkItemOutcome.Rejected rejected) {
        deadLetters.send(message.body(), message.messageId(), rejected);
        return true;
      }
      return outcome instanceof WorkItemOutcome.Succeeded;
    } catch (RuntimeException e) {
      LOG.error("Message {} stays on the queue after a host failure", message.messageId(), e);
      return false;
    }
  }

  /** The fields used from an SQS event's record. */
  private record SqsRecord(String messageId, String receiptHandle, String body, int attempt) {

    static SqsRecord from(JsonNode node) {
      return new SqsRecord(
          node.path("messageId").textValue(),
          node.path("receiptHandle").textValue(),
          node.path("body").textValue(),
          attempt(node.path("attributes").path("ApproximateReceiveCount").asText()));
    }

    private static int attempt(String receiveCount) {
      try {
        return Math.max(1, Integer.parseInt(receiveCount));
      } catch (NumberFormatException e) {
        return 1;
      }
    }
  }

  private record BatchResponse(List<BatchItemFailure> batchItemFailures) {}

  private record BatchItemFailure(String itemIdentifier) {}

  /** Holds the environment's graph; its static initialiser runs during Lambda initialisation. */
  // @spec AWS-WIR-001
  private static final class Graph {
    static final AwsWiring WIRING = AwsWiring.fromEnvironment();
  }
}
