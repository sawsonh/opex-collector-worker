package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sawsonh.opex.collector.aws.testing.LogCapture;
import com.sawsonh.opex.collector.wiring.ConfigurationException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

class LocalPollerTest {

  @RegisterExtension final LogCapture logs = new LogCapture();

  static final ObjectMapper JSON = new ObjectMapper();
  static final String QUEUE =
      "http://localhost:4566/000000000000/opex-local-collector-worker-queue";
  static final String BODY = "{\"tenantId\":\"6b0480d6e2f81b78584bc4d6\",\"jobType\":\"ingest\"}";

  /** Records each invocation's input and context, and answers with {@code respond}. */
  static final class FakeEntryPoint implements RequestStreamHandler {
    final List<JsonNode> inputs = new ArrayList<>();
    final List<Context> contexts = new ArrayList<>();
    Function<JsonNode, String> respond = input -> "{\"batchItemFailures\":[]}";
    Runnable during = () -> {};

    @Override
    public void handleRequest(InputStream input, OutputStream output, Context context)
        throws IOException {
      JsonNode event = JSON.readTree(input);
      inputs.add(event);
      contexts.add(context);
      during.run();
      output.write(respond.apply(event).getBytes(StandardCharsets.UTF_8));
    }
  }

  static Message message(String id, String receiptHandle, String receiveCount) {
    return Message.builder()
        .messageId(id)
        .receiptHandle(receiptHandle)
        .body(BODY)
        .attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, receiveCount))
        .build();
  }

  static ReceiveMessageResponse received(Message... messages) {
    return ReceiveMessageResponse.builder().messages(messages).build();
  }

  final FakeEntryPoint entryPoint = new FakeEntryPoint();
  final SqsClient sqs = mock(SqsClient.class);
  final List<Duration> sleeps = new ArrayList<>();
  final AtomicInteger ids = new AtomicInteger();
  final LocalPoller poller =
      new LocalPoller(
          entryPoint, sqs, QUEUE, sleeps::add, () -> new UUID(0, ids.incrementAndGet()));

  /** Receives {@code first}, then stops the poller on the next receive. */
  void receiveThenStop(ReceiveMessageResponse first) {
    when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
        .thenReturn(first)
        .thenAnswer(
            invocation -> {
              poller.stop();
              return received();
            });
  }

  @Nested
  class Running {

    final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    final Map<String, String> env = new HashMap<>(Map.of("OPEX_PROFILE", "LOCAL"));
    final AtomicInteger builds = new AtomicInteger();

    Supplier<LocalPoller> building(LocalPoller built) {
      return () -> {
        builds.incrementAndGet();
        return built;
      };
    }

    int run(Supplier<LocalPoller> build, String... args) {
      return LocalPoller.run(args, env, build, err, started -> {});
    }

    // @spec AWS-LOC-001
    @ParameterizedTest
    @ValueSource(strings = {"", "Poll", "health-check", "poll fan-out", "fan-out poll", "poll x"})
    void anyOtherArgumentsPrintTheUsageAndExitTwo(String joined) {
      String[] args = joined.isEmpty() ? new String[0] : joined.split(" ");

      assertThat(run(building(poller), args)).isEqualTo(2);
      assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("poll").contains("fan-out");
      assertThat(builds).hasValue(0);
    }

    // @spec AWS-LOC-002
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"QA", "PROD", "local", ""})
    void refusesEveryProfileButLocalBeforeBuildingAnything(String profile) {
      env.put("OPEX_PROFILE", profile);
      if (profile == null) {
        env.remove("OPEX_PROFILE");
      }

      assertThat(run(building(poller), "poll")).isEqualTo(2);
      assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("LOCAL");
      assertThat(builds).hasValue(0);
      verifyNoInteractions(sqs);
    }

    // @spec AWS-LOC-003
    @Test
    void aStartUpErrorIsLoggedAndExitsTwo() {
      Supplier<LocalPoller> failing =
          () -> {
            throw new ConfigurationException("OPEX_COLLECTOR_QUEUE_URL is missing or blank", null);
          };

      assertThat(run(failing, "poll")).isEqualTo(2);
      assertThat(logs.at(Level.ERROR))
          .anySatisfy(
              e ->
                  assertThat(e.getFormattedMessage())
                      .contains("OPEX_COLLECTOR_QUEUE_URL is missing or blank"));
    }

    // @spec AWS-LOC-003
    @Test
    void aFailedLambdaInitialiserIsAStartUpErrorToo() {
      Supplier<LocalPoller> failing =
          () -> {
            throw new ExceptionInInitializerError(
                new ConfigurationException("OPEX_PROFILE is missing", null));
          };

      assertThat(run(failing, "fan-out")).isEqualTo(2);
      assertThat(logs.at(Level.ERROR))
          .anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("OPEX_PROFILE is missing"));
    }

    // @spec AWS-LOC-004
    @Test
    void fanOutInvokesTheEntryPointOnceAndExitsZero() {
      assertThat(run(building(poller), "fan-out")).isEqualTo(0);

      assertThat(entryPoint.inputs).containsExactly(JSON.createObjectNode().put("mode", "fan-out"));
      verifyNoInteractions(sqs);
    }

    // @spec AWS-LOC-004
    @Test
    void aFanOutThatThrowsExitsOne() {
      entryPoint.during =
          () -> {
            throw new IllegalStateException("fan-out published nothing");
          };

      assertThat(run(building(poller), "fan-out")).isEqualTo(1);
      assertThat(logs.at(Level.ERROR)).isNotEmpty();
    }

    // @spec AWS-LOC-009
    @Test
    void pollRunsUntilStoppedThenExitsZero() {
      receiveThenStop(received());
      AtomicBoolean announced = new AtomicBoolean();

      int code =
          LocalPoller.run(
              new String[] {"poll"},
              env,
              building(poller),
              err,
              started -> {
                assertThat(started).isSameAs(poller);
                announced.set(true);
              });

      assertThat(code).isEqualTo(0);
      assertThat(announced).isTrue();
    }
  }

  @Nested
  class Polling {

    // @spec AWS-LOC-005
    @Test
    void receivesOneMessageAtATimeWithALongPollAndTheReceiveCount() {
      receiveThenStop(received());

      poller.poll();

      ArgumentCaptor<ReceiveMessageRequest> request =
          ArgumentCaptor.forClass(ReceiveMessageRequest.class);
      verify(sqs, times(2)).receiveMessage(request.capture());
      ReceiveMessageRequest first = request.getAllValues().get(0);
      assertThat(first.queueUrl()).isEqualTo(QUEUE);
      assertThat(first.maxNumberOfMessages()).isEqualTo(1);
      assertThat(first.waitTimeSeconds()).isEqualTo(20);
      assertThat(first.messageSystemAttributeNames())
          .containsExactly(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
    }

    // @spec AWS-LOC-005, AWS-LOC-007
    @Test
    void handlesEachMessageBeforeReceivingTheNext() {
      receiveThenStop(received(message("m-1", "r-1", "1")));

      poller.poll();

      InOrder order = inOrder(sqs);
      order.verify(sqs).receiveMessage(any(ReceiveMessageRequest.class));
      order.verify(sqs).deleteMessage(any(DeleteMessageRequest.class));
      order.verify(sqs).receiveMessage(any(ReceiveMessageRequest.class));
    }

    // @spec AWS-LOC-006
    @Test
    void passesTheEntryPointAnSqsEventOfOneRecord() throws Exception {
      receiveThenStop(received(message("m-1", "r-1", "3")));

      poller.poll();

      assertThat(entryPoint.inputs).hasSize(1);
      JsonNode expected =
          JSON.readTree(
              """
              {"Records": [{
                "eventSource": "aws:sqs",
                "messageId": "m-1",
                "receiptHandle": "r-1",
                "body": %s,
                "attributes": {"ApproximateReceiveCount": "3"}
              }]}
              """
                  .formatted(JSON.writeValueAsString(BODY)));
      assertThat(entryPoint.inputs.get(0)).isEqualTo(expected);
    }

    // @spec AWS-LOC-007
    @Test
    void deletesAMessageWithNoBatchItemFailure() {
      receiveThenStop(received(message("m-1", "r-1", "1")));

      poller.poll();

      verify(sqs)
          .deleteMessage(
              DeleteMessageRequest.builder().queueUrl(QUEUE).receiptHandle("r-1").build());
    }

    // @spec AWS-LOC-007
    @Test
    void leavesAMessageWhoseBatchItemFailureIsListed() {
      entryPoint.respond = input -> "{\"batchItemFailures\":[{\"itemIdentifier\":\"m-1\"}]}";
      receiveThenStop(received(message("m-1", "r-1", "1")));

      poller.poll();

      verify(sqs, never()).deleteMessage(any(DeleteMessageRequest.class));
    }

    // @spec AWS-LOC-007
    @Test
    void leavesAMessageWhenTheEntryPointThrows() {
      entryPoint.during =
          () -> {
            throw new IllegalStateException("bug");
          };
      receiveThenStop(received(message("m-1", "r-1", "1")));

      poller.poll();

      verify(sqs, never()).deleteMessage(any(DeleteMessageRequest.class));
      assertThat(logs.at(Level.ERROR)).isNotEmpty();
    }

    // @spec AWS-LOC-008
    @Test
    void aFailedReceiveIsLoggedThenRetriedAfterFiveSeconds() {
      when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
          .thenThrow(
              SdkClientException.create("Unable to execute HTTP request: Connection refused"))
          .thenAnswer(
              invocation -> {
                poller.stop();
                return received();
              });

      poller.poll();

      assertThat(sleeps).containsExactly(Duration.ofSeconds(5));
      verify(sqs, times(2)).receiveMessage(any(ReceiveMessageRequest.class));
      assertThat(logs.at(Level.WARN))
          .anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("SdkClientException"));
    }

    // @spec AWS-LOC-008
    @Test
    void aFailedDeleteIsLoggedWithoutTheBodyAndPollingGoesOn() {
      receiveThenStop(received(message("m-1", "r-1", "1")));
      when(sqs.deleteMessage(any(DeleteMessageRequest.class)))
          .thenThrow(SdkClientException.create("Connection refused"));

      poller.poll();

      verify(sqs, times(2)).receiveMessage(any(ReceiveMessageRequest.class));
      assertThat(logs.at(Level.WARN))
          .anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("SdkClientException"));
      assertThat(logs.everything()).doesNotContain(BODY).doesNotContain("6b0480d6e2f81b78584bc4d6");
      assertThat(sleeps).isEmpty();
    }

    // @spec AWS-LOC-009
    @Test
    void stopLetsTheWorkItemInProgressFinishAndNoNewOneStart() throws Exception {
      CountDownLatch working = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      entryPoint.during =
          () -> {
            working.countDown();
            try {
              release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          };
      when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
          .thenReturn(received(message("m-1", "r-1", "1")));
      Thread polling = new Thread(poller::poll);
      polling.start();
      assertThat(working.await(5, TimeUnit.SECONDS)).isTrue();

      Thread stopping = new Thread(poller::stop);
      stopping.start();
      stopping.join(300);
      assertThat(stopping.isAlive()).as("stop waits for the work item in progress").isTrue();

      release.countDown();
      stopping.join(5_000);
      polling.join(5_000);
      assertThat(stopping.isAlive()).isFalse();
      assertThat(polling.isAlive()).isFalse();
      assertThat(entryPoint.inputs).hasSize(1);
      verify(sqs).deleteMessage(any(DeleteMessageRequest.class));
      verify(sqs, times(1)).receiveMessage(any(ReceiveMessageRequest.class));
    }

    // @spec AWS-LOC-009
    @Test
    void stopBetweenWorkItemsReturnsAtOnce() throws Exception {
      Thread stopping = new Thread(poller::stop);
      stopping.start();
      stopping.join(1_000);

      assertThat(stopping.isAlive()).isFalse();
      poller.poll();
      verifyNoInteractions(sqs);
    }

    // @spec AWS-LOC-010
    @Test
    void eachInvocationGetsALocalRequestIdFromANewUuid() {
      when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
          .thenReturn(received(message("m-1", "r-1", "1")))
          .thenReturn(received(message("m-2", "r-2", "1")))
          .thenAnswer(
              invocation -> {
                poller.stop();
                return received();
              });

      poller.poll();

      assertThat(entryPoint.contexts)
          .extracting(Context::getAwsRequestId)
          .containsExactly("local-" + new UUID(0, 1), "local-" + new UUID(0, 2));
    }
  }
}
