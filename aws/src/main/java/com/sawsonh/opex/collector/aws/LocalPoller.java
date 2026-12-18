package com.sawsonh.opex.collector.aws;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

/**
 * LOCAL only: stands in for Lambda on a developer's machine. {@code poll} drives {@link
 * LambdaEntryPoint} from the collector queue in MiniStack, one message at a time; {@code fan-out}
 * invokes it once with {@code {"mode": "fan-out"}}. It decides nothing about a message itself.
 */
// @spec AWS-LOC-001, AWS-LOC-002, AWS-LOC-003, AWS-LOC-004, AWS-LOC-009
public final class LocalPoller {

  private static final Logger LOG = LoggerFactory.getLogger(LocalPoller.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String QUEUE_URL = "OPEX_COLLECTOR_QUEUE_URL";
  private static final String USAGE =
      "Usage: java -cp aws-all.jar " + LocalPoller.class.getName() + " poll|fan-out";
  private static final Duration RECEIVE_RETRY = Duration.ofSeconds(5);
  private static final int WAIT_SECONDS = 20;

  /** Waits; {@code Thread::sleep} outside tests. */
  interface Sleeper {
    void sleep(Duration duration) throws InterruptedException;
  }

  private final RequestStreamHandler entryPoint;
  private final SqsClient sqs;
  private final String queueUrl;
  private final Sleeper sleeper;
  private final Supplier<UUID> ids;
  private final Object working = new Object();
  private volatile boolean stopping;

  LocalPoller(
      RequestStreamHandler entryPoint,
      SqsClient sqs,
      String queueUrl,
      Sleeper sleeper,
      Supplier<UUID> ids) {
    this.entryPoint = entryPoint;
    this.sqs = sqs;
    this.queueUrl = queueUrl;
    this.sleeper = sleeper;
    this.ids = ids;
  }

  public static void main(String[] args) {
    int code =
        run(
            args,
            System.getenv(),
            LocalPoller::fromEnvironment,
            System.err,
            poller ->
                Runtime.getRuntime()
                    .addShutdownHook(
                        new Thread(
                            () -> {
                              poller.stop();
                              // SIGTERM would otherwise end the JVM with status 143.
                              Runtime.getRuntime().halt(0);
                            },
                            "local-poller-stop")));
    if (code != 0) {
      System.exit(code);
    }
  }

  /** Builds the entry point exactly as Lambda does, and an SQS client with the same host config. */
  private static LocalPoller fromEnvironment() {
    Map<String, String> env = System.getenv();
    LambdaEntryPoint entryPoint = new LambdaEntryPoint();
    SqsClient sqs =
        AwsWiring.sqsClient(env, LocalPoller.class.getClassLoader()::getResourceAsStream);
    return new LocalPoller(
        entryPoint,
        sqs,
        AwsWiring.required(env, QUEUE_URL),
        d -> Thread.sleep(d.toMillis()),
        UUID::randomUUID);
  }

  /**
   * Runs the command and returns the exit status. {@code beforePoll} gets the poller before {@code
   * poll} starts, so the caller can arrange for {@link #stop()} on a signal.
   */
  static int run(
      String[] args,
      Map<String, String> env,
      Supplier<LocalPoller> build,
      PrintStream err,
      Consumer<LocalPoller> beforePoll) {
    if (args.length != 1 || !List.of("poll", "fan-out").contains(args[0])) {
      err.println(USAGE);
      return 2;
    }
    if (!"LOCAL".equals(env.get("OPEX_PROFILE"))) {
      err.println(
          "LocalPoller runs only under the LOCAL profile (OPEX_PROFILE=LOCAL), against MiniStack.");
      return 2;
    }
    LocalPoller poller;
    try {
      poller = build.get();
    } catch (RuntimeException | ExceptionInInitializerError e) {
      Throwable cause =
          e instanceof ExceptionInInitializerError && e.getCause() != null ? e.getCause() : e;
      LOG.error("Start-up failed: {}", cause.getMessage());
      return 2;
    }
    if (args[0].equals("fan-out")) {
      return poller.fanOut();
    }
    beforePoll.accept(poller);
    poller.poll();
    return 0;
  }

  int fanOut() {
    try {
      invoke(JSON.createObjectNode().put("mode", "fan-out"));
      return 0;
    } catch (IOException | RuntimeException e) {
      LOG.error("Fan-out failed", e);
      return 1;
    }
  }

  /** Receives and handles one message at a time until {@link #stop()}. */
  // @spec AWS-LOC-005, AWS-LOC-008
  void poll() {
    ReceiveMessageRequest request =
        ReceiveMessageRequest.builder()
            .queueUrl(queueUrl)
            .maxNumberOfMessages(1)
            .waitTimeSeconds(WAIT_SECONDS)
            .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
            .build();
    while (!stopping) {
      List<Message> messages;
      try {
        messages = sqs.receiveMessage(request).messages();
      } catch (RuntimeException e) {
        LOG.warn(
            "Receiving from the queue failed ({}); retrying in 5 seconds",
            e.getClass().getSimpleName());
        pause();
        continue;
      }
      for (Message message : messages) {
        synchronized (working) {
          if (stopping) {
            return;
          }
          handle(message);
        }
      }
    }
  }

  /** Stops receiving; waits for the work item in progress, if any, to finish. */
  void stop() {
    stopping = true;
    synchronized (working) {
      // Entered only once no work item is being handled.
    }
  }

  // @spec AWS-LOC-006, AWS-LOC-007
  private void handle(Message message) {
    JsonNode response;
    try {
      response = invoke(sqsEvent(message));
    } catch (IOException | RuntimeException e) {
      LOG.error("Message {} stays on the queue: the entry point failed", message.messageId(), e);
      return;
    }
    if (!response.path("batchItemFailures").isEmpty()) {
      return;
    }
    try {
      sqs.deleteMessage(
          DeleteMessageRequest.builder()
              .queueUrl(queueUrl)
              .receiptHandle(message.receiptHandle())
              .build());
    } catch (RuntimeException e) {
      LOG.warn(
          "Deleting message {} failed ({}); it will be processed again",
          message.messageId(),
          e.getClass().getSimpleName());
    }
  }

  private static ObjectNode sqsEvent(Message message) {
    ObjectNode event = JSON.createObjectNode();
    ObjectNode record = event.putArray("Records").addObject();
    record.put("eventSource", "aws:sqs");
    record.put("messageId", message.messageId());
    record.put("receiptHandle", message.receiptHandle());
    record.put("body", message.body());
    record
        .putObject("attributes")
        .put(
            "ApproximateReceiveCount",
            message.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT));
    return event;
  }

  // @spec AWS-LOC-010
  private JsonNode invoke(JsonNode input) throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    entryPoint.handleRequest(
        new ByteArrayInputStream(JSON.writeValueAsBytes(input)),
        output,
        new LocalContext("local-" + ids.get()));
    return JSON.readTree(output.toString(StandardCharsets.UTF_8));
  }

  private void pause() {
    try {
      sleeper.sleep(RECEIVE_RETRY);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      stopping = true;
    }
  }

  /** The Lambda context the entry point sees locally: a request ID and nothing else. */
  private record LocalContext(String requestId) implements Context {
    @Override
    public String getAwsRequestId() {
      return requestId;
    }

    @Override
    public String getLogGroupName() {
      return null;
    }

    @Override
    public String getLogStreamName() {
      return null;
    }

    @Override
    public String getFunctionName() {
      return "local-poller";
    }

    @Override
    public String getFunctionVersion() {
      return "local";
    }

    @Override
    public String getInvokedFunctionArn() {
      return null;
    }

    @Override
    public CognitoIdentity getIdentity() {
      return null;
    }

    @Override
    public ClientContext getClientContext() {
      return null;
    }

    @Override
    public int getRemainingTimeInMillis() {
      return Integer.MAX_VALUE;
    }

    @Override
    public int getMemoryLimitInMB() {
      return 0;
    }

    @Override
    public LambdaLogger getLogger() {
      return null;
    }
  }
}
