package com.sawsonh.opex.collector.aws.messaging;

import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.messaging.WorkItemWriter;
import java.util.List;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Publishes ingest items to the collector queue and aggregate items to the aggregator queue. */
public final class SqsWorkItemPublisher implements WorkItemPublisher {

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

  @Override
  public void publish(WorkItem item) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public List<WorkItem> publishAll(List<? extends WorkItem> items) {
    throw new UnsupportedOperationException("not implemented");
  }
}
