package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.aws.messaging.SqsDeadLetterSender;
import com.sawsonh.opex.collector.aws.messaging.SqsWorkItemLease;
import com.sawsonh.opex.collector.aws.messaging.SqsWorkItemPublisher;
import com.sawsonh.opex.collector.aws.secrets.AwsSecretsManagerSecretProvider;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemOutcome;
import com.sawsonh.opex.collector.infrastructure.messaging.WorkItemWriter;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretUnavailableException;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;

/** The AWS adapters against SQS and Secrets Manager emulated by MiniStack. */
@Tag("integration")
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MiniStackIT {

  @Container
  static final GenericContainer<?> MINISTACK =
      new GenericContainer<>(DockerImageName.parse("ministackorg/ministack:1.5.41"))
          .withExposedPorts(4566)
          .waitingFor(Wait.forHttp("/_ministack/health").forStatusCode(200));

  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final Period PERIOD = new Period(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 29));
  static final CorrelationId CORRELATION =
      new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));

  SqsClient sqs;
  SecretsManagerClient secretsManager;
  final WorkItemWriter writer = new WorkItemWriter();

  @BeforeAll
  void clients() {
    URI endpoint =
        URI.create("http://" + MINISTACK.getHost() + ":" + MINISTACK.getMappedPort(4566));
    StaticCredentialsProvider credentials =
        StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
    sqs =
        SqsClient.builder()
            .endpointOverride(endpoint)
            .region(Region.US_EAST_1)
            .credentialsProvider(credentials)
            .httpClient(UrlConnectionHttpClient.create())
            .build();
    secretsManager =
        SecretsManagerClient.builder()
            .endpointOverride(endpoint)
            .region(Region.US_EAST_1)
            .credentialsProvider(credentials)
            .httpClient(UrlConnectionHttpClient.create())
            .build();
  }

  @AfterAll
  void close() {
    sqs.close();
    secretsManager.close();
  }

  String newQueue() {
    return sqs.createQueue(b -> b.queueName("q-" + UUID.randomUUID())).queueUrl();
  }

  List<Message> receiveAll(String queueUrl) {
    List<Message> all = new ArrayList<>();
    while (true) {
      List<Message> batch =
          sqs.receiveMessage(
                  b ->
                      b.queueUrl(queueUrl)
                          .maxNumberOfMessages(10)
                          .waitTimeSeconds(1)
                          .messageAttributeNames("All"))
              .messages();
      if (batch.isEmpty()) {
        return all;
      }
      all.addAll(batch);
    }
  }

  static IngestWorkItem ingest(int n) {
    return new IngestWorkItem(
        TENANT,
        Collector.GITHUB,
        PERIOD,
        new Repo("acme", "repo-" + n),
        new CorrelationId(UUID.nameUUIDFromBytes(("ingest-" + n).getBytes())));
  }

  static AggregateWorkItem aggregate(int n) {
    return new AggregateWorkItem(
        TENANT,
        Collector.GITHUB,
        PERIOD,
        new Repo("Acme", "Repo-" + n),
        new CorrelationId(UUID.nameUUIDFromBytes(("aggregate-" + n).getBytes())));
  }

  @Nested
  class Publisher {

    // @spec AWS-PUB-001, AWS-PUB-002
    @Test
    void sendsEachJobTypeToItsQueueWithTheBodyUnchanged() {
      String collector = newQueue();
      String aggregator = newQueue();
      SqsWorkItemPublisher publisher = new SqsWorkItemPublisher(sqs, writer, collector, aggregator);

      publisher.publish(aggregate(1));
      publisher.publish(ingest(1));

      assertThat(receiveAll(aggregator))
          .singleElement()
          .satisfies(
              m -> {
                assertThat(m.body()).isEqualTo(writer.write(aggregate(1)));
                assertThat(m.messageAttributes()).isEmpty();
              });
      assertThat(receiveAll(collector))
          .singleElement()
          .satisfies(m -> assertThat(m.body()).isEqualTo(writer.write(ingest(1))));
    }

    // @spec AWS-PUB-003
    @Test
    void publishesTwentyThreeItemsInBatches() {
      String collector = newQueue();
      List<WorkItem> items = new ArrayList<>();
      IntStream.range(0, 23).forEach(n -> items.add(ingest(n)));

      assertThat(new SqsWorkItemPublisher(sqs, writer, collector, newQueue()).publishAll(items))
          .isEmpty();

      assertThat(receiveAll(collector))
          .extracting(Message::body)
          .containsExactlyInAnyOrderElementsOf(items.stream().map(writer::write).toList());
    }

    // @spec AWS-PUB-004
    @Test
    void reportsTheItemsForAQueueThatDoesNotExist() {
      String collector = newQueue();
      String missing = collector.replaceAll("q-[^/]+$", "missing-" + UUID.randomUUID());
      List<WorkItem> items = List.of(ingest(0), aggregate(0), ingest(1), aggregate(1));

      List<WorkItem> failed =
          new SqsWorkItemPublisher(sqs, writer, collector, missing).publishAll(items);

      assertThat(failed).containsExactly(aggregate(0), aggregate(1));
      assertThat(receiveAll(collector)).hasSize(2);
    }

    // @spec AWS-PUB-002
    @Test
    void throwsWhenTheQueueDoesNotExist() {
      String missing = newQueue().replaceAll("q-[^/]+$", "missing-" + UUID.randomUUID());
      SqsWorkItemPublisher publisher = new SqsWorkItemPublisher(sqs, writer, missing, missing);
      assertThatThrownBy(() -> publisher.publish(aggregate(1)))
          .isInstanceOf(
              com.sawsonh.opex.collector.application.port.out.WorkItemPublishException.class);
    }
  }

  @Nested
  class Lease {

    Message sendAndReceive(String queue) {
      sqs.sendMessage(b -> b.queueUrl(queue).messageBody("{}"));
      return sqs.receiveMessage(b -> b.queueUrl(queue).visibilityTimeout(300).waitTimeSeconds(1))
          .messages()
          .get(0);
    }

    // @spec AWS-LEASE-001
    @Test
    void makesTheMessageVisibleAfterTheDelay() {
      String queue = newQueue();
      Message message = sendAndReceive(queue);
      assertThat(receiveAll(queue)).isEmpty();

      new SqsWorkItemLease(sqs, queue, message.receiptHandle()).setRetryDelay(Duration.ZERO);

      assertThat(receiveAll(queue))
          .singleElement()
          .satisfies(m -> assertThat(m.messageId()).isEqualTo(message.messageId()));
    }

    // @spec AWS-LEASE-001
    @Test
    void keepsTheMessageHiddenForALongerDelay() {
      String queue = newQueue();
      Message message = sendAndReceive(queue);

      new SqsWorkItemLease(sqs, queue, message.receiptHandle())
          .setRetryDelay(Duration.ofMinutes(1));

      assertThat(receiveAll(queue)).isEmpty();
    }
  }

  @Nested
  class DeadLetters {

    static final String BODY = "{\"tenantId\": \"6b0480d6e2f81b78584bc4d6\", \"x\": [1, 2]}";

    static String attribute(Message m, String name) {
      MessageAttributeValue value = m.messageAttributes().get(name);
      assertThat(value).as(name).isNotNull();
      assertThat(value.dataType()).isEqualTo("String");
      return value.stringValue();
    }

    // @spec AWS-WI-005
    @Test
    void sendsTheBodyUnchangedWithTheRejectionAttributes() {
      String dlq = newQueue();
      new SqsDeadLetterSender(sqs, dlq)
          .send(
              BODY,
              "m-1",
              new WorkItemOutcome.Rejected(
                  RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found", CORRELATION));

      assertThat(receiveAll(dlq))
          .singleElement()
          .satisfies(
              m -> {
                assertThat(m.body()).isEqualTo(BODY);
                assertThat(m.messageAttributes())
                    .containsOnlyKeys(
                        "opex-rejection-reason",
                        "opex-rejection-detail",
                        "opex-correlation-id",
                        "opex-source-message-id");
                assertThat(attribute(m, "opex-rejection-reason"))
                    .isEqualTo("SOURCE_UNIT_NOT_FOUND");
                assertThat(attribute(m, "opex-rejection-detail")).isEqualTo("repository not found");
                assertThat(attribute(m, "opex-correlation-id"))
                    .isEqualTo("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
                assertThat(attribute(m, "opex-source-message-id")).isEqualTo("m-1");
              });
    }

    // @spec AWS-WI-005
    @Test
    void leavesOutTheDetailAndCorrelationIdWhenAbsent() {
      String dlq = newQueue();
      RejectionCategory category = RejectionCategory.values()[0];
      new SqsDeadLetterSender(sqs, dlq)
          .send("not json", "m-2", new WorkItemOutcome.Rejected(category, null, null));

      assertThat(receiveAll(dlq))
          .singleElement()
          .satisfies(
              m -> {
                assertThat(m.body()).isEqualTo("not json");
                assertThat(m.messageAttributes())
                    .containsOnlyKeys("opex-rejection-reason", "opex-source-message-id");
                assertThat(attribute(m, "opex-rejection-reason")).isEqualTo(category.name());
              });
    }

    // @spec AWS-WI-006
    @Test
    void throwsWhenTheSendFails() {
      String missing = newQueue().replaceAll("q-[^/]+$", "missing-" + UUID.randomUUID());
      assertThatThrownBy(
              () ->
                  new SqsDeadLetterSender(sqs, missing)
                      .send(
                          BODY,
                          "m-3",
                          new WorkItemOutcome.Rejected(RejectionCategory.values()[0], null, null)))
          .isInstanceOf(RuntimeException.class);
    }
  }

  @Nested
  class Secrets {

    final AwsSecretsManagerSecretProvider provider =
        new AwsSecretsManagerSecretProvider(secretsManager);

    String create(String value) {
      String name = "opex/local/test-" + UUID.randomUUID();
      secretsManager.createSecret(b -> b.name(name).secretString(value));
      return name;
    }

    // @spec AWS-SEC-001
    @Test
    void readsAPlaintextSecret() {
      assertThat(provider.plaintext(create("ghp_local_test_token")))
          .isEqualTo("ghp_local_test_token");
    }

    // @spec AWS-SEC-002
    @Test
    void readsAKeyValueSecret() {
      String name =
          create(
              "{\"mongodb-uri\": \"mongodb://localhost:27017\", \"mongodb-user\": \"u\","
                  + " \"mongodb-pass\": \"p\", \"mongodb-database\": \"opex_local\"}");
      assertThat(provider.keyValues(name))
          .containsExactlyInAnyOrderEntriesOf(
              Map.of(
                  "mongodb-uri", "mongodb://localhost:27017",
                  "mongodb-user", "u",
                  "mongodb-pass", "p",
                  "mongodb-database", "opex_local"));
    }

    // @spec AWS-SEC-003
    @Test
    void failsCleanlyForAMissingSecret() {
      String name = "opex/local/missing-" + UUID.randomUUID();
      assertThatThrownBy(() -> provider.plaintext(name))
          .isInstanceOf(SecretUnavailableException.class)
          .hasMessageContaining(name);
    }

    // @spec AWS-SEC-003
    @Test
    void failsCleanlyForABinarySecret() {
      String name = "opex/local/binary-" + UUID.randomUUID();
      secretsManager.createSecret(
          b -> b.name(name).secretBinary(SdkBytes.fromUtf8String("binary-content")));
      assertThatThrownBy(() -> provider.plaintext(name))
          .isInstanceOf(SecretUnavailableException.class)
          .hasMessageContaining(name)
          .hasMessageNotContaining("binary-content");
    }

    // @spec AWS-SEC-003
    @Test
    void failsCleanlyForAMalformedKeyValueSecret() {
      String name = create("{\"mongodb-pass\": \"malformed-content\"");
      assertThatThrownBy(() -> provider.keyValues(name))
          .isInstanceOf(SecretUnavailableException.class)
          .hasMessageContaining(name)
          .hasMessageNotContaining("malformed-content");
    }
  }
}
