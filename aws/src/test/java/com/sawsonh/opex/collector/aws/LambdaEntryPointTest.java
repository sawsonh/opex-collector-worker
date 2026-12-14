package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.amazonaws.services.lambda.runtime.Context;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.aws.messaging.DeadLetterSender;
import com.sawsonh.opex.collector.aws.testing.LogCapture;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.infrastructure.inbound.HealthCheckFailedException;
import com.sawsonh.opex.collector.infrastructure.inbound.HealthReport;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemDelivery;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class LambdaEntryPointTest {

  @RegisterExtension final LogCapture logs = new LogCapture();

  static final ObjectMapper JSON = new ObjectMapper();
  static final String BODY = "{\"tenantId\":\"6b0480d6e2f81b78584bc4d6\",\"jobType\":\"ingest\"}";
  static final CorrelationId CORRELATION =
      new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));

  /** Records each dead-letter send; can be told to fail. */
  static final class FakeDeadLetters implements DeadLetterSender {
    record Sent(String body, String sourceMessageId, WorkItemOutcome.Rejected rejection) {}

    final List<Sent> sent = new ArrayList<>();
    boolean fail;

    @Override
    public void send(String body, String sourceMessageId, WorkItemOutcome.Rejected rejection) {
      if (fail) {
        throw new IllegalStateException("dead-letter queue unavailable");
      }
      sent.add(new Sent(body, sourceMessageId, rejection));
    }
  }

  /** Hands out a lease per receipt handle and remembers which handles it was asked for. */
  static final class FakeLeases implements Function<String, WorkItemLease> {
    final List<String> receiptHandles = new ArrayList<>();
    final List<WorkItemLease> issued = new ArrayList<>();

    @Override
    public WorkItemLease apply(String receiptHandle) {
      receiptHandles.add(receiptHandle);
      WorkItemLease lease = (Duration delay) -> {};
      issued.add(lease);
      return lease;
    }
  }

  final InboundDispatcher dispatcher = mock(InboundDispatcher.class);
  final FakeDeadLetters deadLetters = new FakeDeadLetters();
  final FakeLeases leases = new FakeLeases();
  final Context context = mock(Context.class);

  LambdaEntryPointTest() {
    when(context.getAwsRequestId()).thenReturn("req-7d1f");
  }

  LambdaEntryPoint entryPoint() {
    return new LambdaEntryPoint(dispatcher, deadLetters, leases);
  }

  JsonNode invoke(String input) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    entryPoint()
        .handleRequest(
            new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out, context);
    return JSON.readTree(out.toByteArray());
  }

  static ObjectNode record(String messageId, String receiveCount) {
    ObjectNode record = JSON.createObjectNode();
    record.put("messageId", messageId);
    record.put("receiptHandle", "rh-" + messageId);
    record.put("body", BODY);
    record.put("eventSource", "aws:sqs");
    record.put("eventSourceARN", "arn:aws:sqs:eu-west-1:000000000000:collector");
    ObjectNode attributes = record.putObject("attributes");
    if (receiveCount != null) {
      attributes.put("ApproximateReceiveCount", receiveCount);
    }
    attributes.put("SentTimestamp", "1764460800000");
    record.putObject("messageAttributes");
    return record;
  }

  static String sqsEvent(ObjectNode... records) {
    ObjectNode event = JSON.createObjectNode();
    ArrayNode array = event.putArray("Records");
    for (ObjectNode record : records) {
      array.add(record);
    }
    return event.toString();
  }

  static List<String> failures(JsonNode response) {
    List<String> ids = new ArrayList<>();
    response.get("batchItemFailures").forEach(f -> ids.add(f.get("itemIdentifier").asText()));
    return ids;
  }

  WorkItemDelivery dispatched() {
    ArgumentCaptor<WorkItemDelivery> delivery = ArgumentCaptor.forClass(WorkItemDelivery.class);
    verify(dispatcher).workItem(delivery.capture());
    return delivery.getValue();
  }

  @Nested
  class Recognition {

    // @spec AWS-EP-001
    @Test
    void handlesAnSqsEvent() throws Exception {
      when(dispatcher.workItem(any())).thenReturn(new WorkItemOutcome.Succeeded());
      invoke(sqsEvent(record("m-1", "1")));
      verify(dispatcher).workItem(any());
      verify(dispatcher, never()).scheduleTick();
      verify(dispatcher, never()).healthCheck();
    }

    // @spec AWS-EP-002
    @Test
    void runsFanOutForTheFanOutMode() throws Exception {
      invoke("{\"mode\": \"fan-out\"}");
      verify(dispatcher).scheduleTick();
      verify(dispatcher, never()).workItem(any());
    }

    // @spec AWS-EP-003
    @Test
    void runsTheHealthCheckForTheHealthCheckMode() throws Exception {
      when(dispatcher.healthCheck()).thenReturn(new HealthReport("UP", Map.of()));
      invoke("{\"mode\": \"health-check\"}");
      verify(dispatcher).healthCheck();
      verify(dispatcher, never()).scheduleTick();
    }

    // @spec AWS-EP-004
    @ParameterizedTest
    @ValueSource(
        strings = {
          "{\"mode\": \"fan-out\", \"x\": 1}",
          "{\"mode\": \"FAN-OUT\"}",
          "{\"mode\": \"aggregate\"}",
          "{\"mode\": 1}",
          "{}",
          "{\"Records\": []}",
          "{\"Records\": {}}",
          "{\"Records\": [{\"eventSource\": \"aws:kinesis\", \"body\": \"secret-ish\"}]}",
          "{\"Records\": [{\"eventSource\": \"aws:sqs\", \"messageId\": \"a\", \"body\": \"b\"},"
              + " {\"eventSource\": \"aws:sns\"}]}",
          "{\"Records\": [{\"messageId\": \"a\", \"body\": \"b\"}]}",
          "[]",
          "\"fan-out\"",
          "null",
          "not json at all"
        })
    void failsAndLogsWithoutTheInputWhenTheInputIsUnrecognised(String input) {
      assertThatThrownBy(() -> invoke(input)).isInstanceOf(RuntimeException.class);
      verifyNoInteractions(dispatcher);
      assertThat(logs.everything()).containsIgnoringCase("unrecognised");
      assertThat(logs.everything()).doesNotContain("secret-ish").doesNotContain("not json at all");
    }

    // @spec AWS-EP-004
    @Test
    void failsWhenTheInputIsEmpty() {
      assertThatThrownBy(() -> invoke("")).isInstanceOf(RuntimeException.class);
      verifyNoInteractions(dispatcher);
      assertThat(logs.everything()).containsIgnoringCase("unrecognised");
    }
  }

  @Nested
  class InvocationLogLine {

    List<ILoggingEvent> requestLines() {
      return logs.events().stream()
          .filter(e -> e.getFormattedMessage().contains("req-7d1f"))
          .toList();
    }

    // @spec AWS-EP-005
    @Test
    void logsTheRequestIdAndKindBeforeDispatchingAWorkItem() throws Exception {
      List<Integer> linesAtDispatch = new ArrayList<>();
      when(dispatcher.workItem(any()))
          .thenAnswer(
              call -> {
                linesAtDispatch.add(requestLines().size());
                return new WorkItemOutcome.Succeeded();
              });
      invoke(sqsEvent(record("m-1", "1")));
      assertThat(linesAtDispatch).containsExactly(1);
      assertThat(requestLines()).singleElement().satisfies(l -> assertKind(l, "sqs"));
    }

    // @spec AWS-EP-005
    @Test
    void logsTheRequestIdAndKindBeforeAFanOutRun() throws Exception {
      List<Integer> linesAtDispatch = new ArrayList<>();
      doAnswer(
              call -> {
                linesAtDispatch.add(requestLines().size());
                return null;
              })
          .when(dispatcher)
          .scheduleTick();
      invoke("{\"mode\": \"fan-out\"}");
      assertThat(linesAtDispatch).containsExactly(1);
      assertThat(requestLines()).singleElement().satisfies(l -> assertKind(l, "fan-out"));
    }

    // @spec AWS-EP-005
    @Test
    void logsTheRequestIdAndKindBeforeAHealthCheck() throws Exception {
      List<Integer> linesAtDispatch = new ArrayList<>();
      when(dispatcher.healthCheck())
          .thenAnswer(
              call -> {
                linesAtDispatch.add(requestLines().size());
                return new HealthReport("UP", Map.of());
              });
      invoke("{\"mode\": \"health-check\"}");
      assertThat(linesAtDispatch).containsExactly(1);
      assertThat(requestLines()).singleElement().satisfies(l -> assertKind(l, "health-check"));
    }

    void assertKind(ILoggingEvent line, String kind) {
      assertThat(line.getLevel()).isEqualTo(Level.INFO);
      assertThat(line.getFormattedMessage()).contains(kind);
    }
  }

  @Nested
  class FanOut {

    // @spec AWS-FO-001
    @Test
    void answersDone() throws Exception {
      assertThat(invoke("{\"mode\": \"fan-out\"}"))
          .isEqualTo(JSON.readTree("{\"status\": \"done\"}"));
    }

    // @spec AWS-FO-001
    @Test
    void failsTheInvocationWhenFanOutThrows() {
      doAnswer(
              call -> {
                throw new IllegalStateException("nothing published");
              })
          .when(dispatcher)
          .scheduleTick();
      assertThatThrownBy(() -> invoke("{\"mode\": \"fan-out\"}"))
          .isInstanceOf(RuntimeException.class);
      verify(dispatcher).scheduleTick();
    }
  }

  @Nested
  class HealthCheck {

    // @spec AWS-HC-001
    @Test
    void answersWithTheReport() throws Exception {
      when(dispatcher.healthCheck())
          .thenReturn(new HealthReport("UP", Map.of("dataStore", "UP", "secrets", "UP")));
      assertThat(invoke("{\"mode\": \"health-check\"}"))
          .isEqualTo(
              JSON.readTree(
                  "{\"status\": \"UP\", \"checks\": {\"dataStore\": \"UP\", \"secrets\": \"UP\"}}"));
    }

    // @spec AWS-HC-001
    @Test
    void failsWithOnlyTheReasonCodeWhenTheCheckFails() {
      String detail = "mongodb+srv://collector:pa55word@cluster0.example.mongodb.net";
      when(dispatcher.healthCheck())
          .thenThrow(
              new HealthCheckFailedException(
                  "DATA_STORE_UNREACHABLE", new IllegalStateException(detail)));
      assertThatThrownBy(() -> invoke("{\"mode\": \"health-check\"}"))
          .isInstanceOf(RuntimeException.class)
          .hasMessage("DATA_STORE_UNREACHABLE")
          .hasNoCause()
          .satisfies(e -> assertThat(e.toString()).doesNotContain("pa55word"));
      assertThat(logs.everything()).doesNotContain("pa55word");
    }
  }

  @Nested
  class WorkItems {

    // @spec AWS-WI-001
    @Test
    void dispatchesOnlyTheFirstRecordAndReportsTheOthersAsFailures() throws Exception {
      when(dispatcher.workItem(any())).thenReturn(new WorkItemOutcome.Succeeded());
      JsonNode response =
          invoke(sqsEvent(record("m-1", "1"), record("m-2", "1"), record("m-3", "2")));
      assertThat(dispatched().messageId()).isEqualTo("m-1");
      assertThat(failures(response)).containsExactly("m-2", "m-3");
      assertThat(logs.at(Level.WARN))
          .singleElement()
          .satisfies(w -> assertThat(w.getFormattedMessage()).contains("3"));
    }

    // @spec AWS-WI-002
    @Test
    void buildsTheDeliveryFromTheRecord() throws Exception {
      when(dispatcher.workItem(any())).thenReturn(new WorkItemOutcome.Succeeded());
      invoke(sqsEvent(record("m-1", "3")));
      WorkItemDelivery delivery = dispatched();
      assertThat(delivery.body()).isEqualTo(BODY);
      assertThat(delivery.messageId()).isEqualTo("m-1");
      assertThat(delivery.attempt()).isEqualTo(3);
      assertThat(leases.receiptHandles).containsExactly("rh-m-1");
      assertThat(delivery.lease()).isSameAs(leases.issued.get(0));
    }

    // @spec AWS-WI-002
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "0", "-1", "two", "1.5", "99999999999"})
    void countsAMissingOrMalformedReceiveCountAsTheFirstAttempt(String receiveCount)
        throws Exception {
      when(dispatcher.workItem(any())).thenReturn(new WorkItemOutcome.Succeeded());
      invoke(sqsEvent(record("m-1", receiveCount)));
      assertThat(dispatched().attempt()).isEqualTo(1);
    }

    // @spec AWS-WI-003, AWS-WI-007
    @Test
    void reportsNoFailureWhenTheWorkItemSucceeded() throws Exception {
      when(dispatcher.workItem(any())).thenReturn(new WorkItemOutcome.Succeeded());
      JsonNode response = invoke(sqsEvent(record("m-1", "1")));
      assertThat(response).isEqualTo(JSON.readTree("{\"batchItemFailures\": []}"));
      assertThat(deadLetters.sent).isEmpty();
    }

    // @spec AWS-WI-004, AWS-WI-007
    @Test
    void reportsAFailureWhenTheWorkItemFailed() throws Exception {
      when(dispatcher.workItem(any()))
          .thenReturn(new WorkItemOutcome.Failed(FailureCategory.SOURCE_UNAVAILABLE));
      JsonNode response = invoke(sqsEvent(record("m-1", "2")));
      assertThat(response)
          .isEqualTo(JSON.readTree("{\"batchItemFailures\": [{\"itemIdentifier\": \"m-1\"}]}"));
      assertThat(deadLetters.sent).isEmpty();
    }

    // @spec AWS-WI-005
    @Test
    void deadLettersARejectedWorkItemAndReportsNoFailure() throws Exception {
      WorkItemOutcome.Rejected rejected =
          new WorkItemOutcome.Rejected(
              RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found", CORRELATION);
      when(dispatcher.workItem(any())).thenReturn(rejected);
      JsonNode response = invoke(sqsEvent(record("m-1", "1")));
      assertThat(failures(response)).isEmpty();
      assertThat(deadLetters.sent).containsExactly(new FakeDeadLetters.Sent(BODY, "m-1", rejected));
    }

    // @spec AWS-WI-005
    @Test
    void deadLettersARejectionWithoutDetailOrCorrelationId() throws Exception {
      WorkItemOutcome.Rejected rejected =
          new WorkItemOutcome.Rejected(RejectionCategory.values()[0], null, null);
      when(dispatcher.workItem(any())).thenReturn(rejected);
      JsonNode response = invoke(sqsEvent(record("m-1", "1")));
      assertThat(failures(response)).isEmpty();
      assertThat(deadLetters.sent).containsExactly(new FakeDeadLetters.Sent(BODY, "m-1", rejected));
    }

    // @spec AWS-WI-006
    @Test
    void reportsAFailureWhenTheDeadLetterSendFails() throws Exception {
      when(dispatcher.workItem(any()))
          .thenReturn(
              new WorkItemOutcome.Rejected(
                  RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name", CORRELATION));
      deadLetters.fail = true;
      assertThat(failures(invoke(sqsEvent(record("m-1", "1"))))).containsExactly("m-1");
    }

    // @spec AWS-WI-006
    @Test
    void reportsAFailureAndLogsWhenTheDispatcherThrows() throws Exception {
      when(dispatcher.workItem(any())).thenThrow(new IllegalStateException("bug"));
      assertThat(failures(invoke(sqsEvent(record("m-1", "1"))))).containsExactly("m-1");
      assertThat(logs.at(Level.ERROR))
          .anySatisfy(e -> assertThat(e.getThrowableProxy()).isNotNull());
    }
  }
}
