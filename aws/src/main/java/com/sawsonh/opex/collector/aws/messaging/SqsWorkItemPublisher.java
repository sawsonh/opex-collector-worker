package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.application.port.out.WorkItemPublishException;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.messaging.WorkItemWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

/** Publishes ingest items to the collector queue and aggregate items to the aggregator queue. */
public final class SqsWorkItemPublisher implements WorkItemPublisher {

  private static final Logger LOG = LoggerFactory.getLogger(SqsWorkItemPublisher.class);

  /** SQS's limit on entries per batch. */
  private static final int BATCH_SIZE = 10;

  private final SqsClient sqs;
  private final WorkItemWriter writer;
  private final String collectorQueueUrl;
  private final String aggregatorQueueUrl;

  public SqsWorkItemPublisher(
      SqsClient sqs, WorkItemWriter writer, String collectorQueueUrl, String aggregatorQueueUrl) {
    this.sqs = sqs;
    this.writer = writer;
    this.collectorQueueUrl = collectorQueueUrl;
    this.aggregatorQueueUrl = aggregatorQueueUrl;
  }

  // @spec AWS-PUB-002
  @Override
  public void publish(WorkItem item) {
    SendMessageRequest request =
        SendMessageRequest.builder()
            .queueUrl(queueUrl(item))
            .messageBody(writer.write(item))
            .build();
    try {
      sqs.sendMessage(request);
    } catch (SdkException e) {
      throw new WorkItemPublishException("Work item couldn't be sent", e);
    }
  }

  // @spec AWS-PUB-003, AWS-PUB-004
  @Override
  public List<WorkItem> publishAll(List<? extends WorkItem> items) {
    Map<String, List<WorkItem>> byQueue = new LinkedHashMap<>();
    for (WorkItem item : items) {
      byQueue.computeIfAbsent(queueUrl(item), url -> new ArrayList<>()).add(item);
    }
    List<WorkItem> failed = new ArrayList<>();
    byQueue.forEach(
        (queueUrl, queued) -> {
          for (int from = 0; from < queued.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, queued.size());
            failed.addAll(sendBatch(queueUrl, queued.subList(from, to)));
          }
        });
    return failed;
  }

  /** Sends one batch and returns the items that weren't sent. */
  private List<WorkItem> sendBatch(String queueUrl, List<WorkItem> batch) {
    List<SendMessageBatchRequestEntry> entries = new ArrayList<>();
    for (int i = 0; i < batch.size(); i++) {
      entries.add(
          SendMessageBatchRequestEntry.builder()
              .id(String.valueOf(i))
              .messageBody(writer.write(batch.get(i)))
              .build());
    }
    try {
      return sqs
          .sendMessageBatch(
              SendMessageBatchRequest.builder().queueUrl(queueUrl).entries(entries).build())
          .failed()
          .stream()
          .map(BatchResultErrorEntry::id)
          .map(Integer::valueOf)
          .sorted()
          .map(batch::get)
          .toList();
    } catch (SdkException e) {
      LOG.warn("A batch of {} work items couldn't be sent", batch.size(), e);
      return batch;
    }
  }

  // @spec AWS-PUB-001
  private String queueUrl(WorkItem item) {
    return item instanceof IngestWorkItem ? collectorQueueUrl : aggregatorQueueUrl;
  }
}
