package com.sawsonh.opex.collector.aws.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.application.port.out.WorkItemPublishException;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.messaging.WorkItemWriter;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResultEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;

class SqsWorkItemPublisherTest {

  static final String COLLECTOR = "https://sqs.eu-west-1.amazonaws.com/000000000000/collector";
  static final String AGGREGATOR = "https://sqs.eu-west-1.amazonaws.com/000000000000/aggregator";
  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final Period PERIOD = new Period(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 29));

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
        new Repo("acme", "repo-" + n),
        new CorrelationId(UUID.nameUUIDFromBytes(("aggregate-" + n).getBytes())));
  }

  /** Records requests; fails the batch entries or calls it is told to. */
  static final class FakeSqs implements SqsClient {
    final List<SendMessageRequest> sends = new ArrayList<>();
    final List<SendMessageBatchRequest> batches = new ArrayList<>();
    Predicate<SendMessageBatchRequest> throwFor = b -> false;
    Predicate<SendMessageBatchRequestEntry> failEntry = e -> false;
    boolean sendThrows;

    @Override
    public SendMessageResponse sendMessage(SendMessageRequest request) {
      sends.add(request);
      if (sendThrows) {
        throw SdkClientException.create("connection reset");
      }
      return SendMessageResponse.builder().messageId("sent-" + sends.size()).build();
    }

    @Override
    public SendMessageBatchResponse sendMessageBatch(SendMessageBatchRequest request) {
      batches.add(request);
      if (throwFor.test(request)) {
        throw AwsServiceException.builder().message("throttled").build();
      }
      List<SendMessageBatchResultEntry> ok = new ArrayList<>();
      List<BatchResultErrorEntry> failed = new ArrayList<>();
      for (SendMessageBatchRequestEntry entry : request.entries()) {
        if (failEntry.test(entry)) {
          failed.add(
              BatchResultErrorEntry.builder()
                  .id(entry.id())
                  .code("InternalError")
                  .senderFault(false)
                  .build());
        } else {
          ok.add(SendMessageBatchResultEntry.builder().id(entry.id()).messageId("x").build());
        }
      }
      return SendMessageBatchResponse.builder().successful(ok).failed(failed).build();
    }

    @Override
    public String serviceName() {
      return "sqs";
    }

    @Override
    public void close() {}
  }

  final FakeSqs sqs = new FakeSqs();
  final WorkItemWriter writer = new WorkItemWriter();
  final SqsWorkItemPublisher publisher =
      new SqsWorkItemPublisher(sqs, writer, COLLECTOR, AGGREGATOR);

  @Nested
  class Publish {

    // @spec AWS-PUB-001, AWS-PUB-002
    @Test
    void sendsAnAggregateWorkItemToTheAggregatorQueue() {
      publisher.publish(aggregate(1));
      assertThat(sqs.sends)
          .singleElement()
          .satisfies(
              r -> {
                assertThat(r.queueUrl()).isEqualTo(AGGREGATOR);
                assertThat(r.messageBody()).isEqualTo(writer.write(aggregate(1)));
                assertThat(r.messageAttributes()).isEmpty();
                assertThat(r.delaySeconds()).isNull();
              });
    }

    // @spec AWS-PUB-001, AWS-PUB-002
    @Test
    void sendsAnIngestWorkItemToTheCollectorQueue() {
      publisher.publish(ingest(1));
      assertThat(sqs.sends)
          .singleElement()
          .satisfies(r -> assertThat(r.queueUrl()).isEqualTo(COLLECTOR));
    }

    // @spec AWS-PUB-002
    @Test
    void throwsTheNeutralExceptionOnAnSdkError() {
      sqs.sendThrows = true;
      assertThatThrownBy(() -> publisher.publish(aggregate(1)))
          .isInstanceOf(WorkItemPublishException.class);
    }
  }

  @Nested
  class PublishAll {

    // @spec AWS-PUB-001, AWS-PUB-003
    @Test
    void sendsBatchesOfAtMostTenInOrderWithPositionIds() {
      List<WorkItem> items = new ArrayList<>();
      IntStream.range(0, 23).forEach(n -> items.add(ingest(n)));

      assertThat(publisher.publishAll(items)).isEmpty();

      assertThat(sqs.batches).extracting(b -> b.entries().size()).containsExactly(10, 10, 3);
      assertThat(sqs.batches).allSatisfy(b -> assertThat(b.queueUrl()).isEqualTo(COLLECTOR));
      List<String> bodies =
          sqs.batches.stream()
              .flatMap(b -> b.entries().stream())
              .map(e -> e.messageBody())
              .toList();
      assertThat(bodies).containsExactlyElementsOf(items.stream().map(writer::write).toList());
      for (SendMessageBatchRequest batch : sqs.batches) {
        assertThat(batch.entries())
            .extracting(SendMessageBatchRequestEntry::id)
            .containsExactlyElementsOf(
                IntStream.range(0, batch.entries().size()).mapToObj(String::valueOf).toList());
        assertThat(batch.entries())
            .allSatisfy(
                e -> {
                  assertThat(e.messageAttributes()).isEmpty();
                  assertThat(e.delaySeconds()).isNull();
                });
      }
    }

    // @spec AWS-PUB-001, AWS-PUB-003
    @Test
    void groupsItemsByQueueKeepingTheirOrder() {
      List<WorkItem> items = List.of(ingest(0), aggregate(0), ingest(1), aggregate(1), ingest(2));
      publisher.publishAll(items);
      assertThat(sqs.batches).hasSize(2);
      SendMessageBatchRequest collector =
          sqs.batches.stream()
              .filter(b -> b.queueUrl().equals(COLLECTOR))
              .findFirst()
              .orElseThrow();
      SendMessageBatchRequest aggregator =
          sqs.batches.stream()
              .filter(b -> b.queueUrl().equals(AGGREGATOR))
              .findFirst()
              .orElseThrow();
      assertThat(collector.entries())
          .extracting(SendMessageBatchRequestEntry::messageBody)
          .containsExactly(
              writer.write(ingest(0)), writer.write(ingest(1)), writer.write(ingest(2)));
      assertThat(aggregator.entries())
          .extracting(SendMessageBatchRequestEntry::messageBody)
          .containsExactly(writer.write(aggregate(0)), writer.write(aggregate(1)));
    }

    // @spec AWS-PUB-004
    @Test
    void returnsTheEntriesListedAsFailed() {
      List<WorkItem> items = new ArrayList<>();
      IntStream.range(0, 12).forEach(n -> items.add(ingest(n)));
      String failingBody = writer.write(ingest(11));
      sqs.failEntry = e -> e.messageBody().equals(failingBody);
      assertThat(publisher.publishAll(items)).containsExactly(ingest(11));
    }

    // @spec AWS-PUB-004
    @Test
    void returnsEveryEntryOfABatchWhoseCallThrewAndCarriesOn() {
      List<WorkItem> items = new ArrayList<>();
      IntStream.range(0, 23).forEach(n -> items.add(ingest(n)));
      sqs.throwFor = b -> sqs.batches.size() == 2;
      assertThat(publisher.publishAll(items)).containsExactlyElementsOf(items.subList(10, 20));
      assertThat(sqs.batches).hasSize(3);
    }

    // @spec AWS-PUB-003
    @Test
    void sendsNothingForNoItems() {
      assertThat(publisher.publishAll(List.of())).isEmpty();
      assertThat(sqs.batches).isEmpty();
    }
  }
}
