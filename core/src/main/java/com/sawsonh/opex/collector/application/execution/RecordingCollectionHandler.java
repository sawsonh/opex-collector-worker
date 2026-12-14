package com.sawsonh.opex.collector.application.execution;

import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublishException;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Records a collection in job executions around a collector's handler, then hands over. */
public final class RecordingCollectionHandler implements IngestHandler {

  private static final Logger LOG = LoggerFactory.getLogger(RecordingCollectionHandler.class);

  private final CollectionHandler handler;
  private final JobExecutionRepository jobExecutions;
  private final WorkItemPublisher publisher;
  private final Clock clock;

  public RecordingCollectionHandler(
      CollectionHandler handler,
      JobExecutionRepository jobExecutions,
      WorkItemPublisher publisher,
      Clock clock) {
    this.handler = handler;
    this.jobExecutions = jobExecutions;
    this.publisher = publisher;
    this.clock = clock;
  }

  // @spec JOB-REC-002, JOB-REC-003, JOB-REC-004, JOB-REC-011
  @Override
  public Result<Void> handle(IngestCommand command, CorrelationId correlationId) {
    CollectingOutcome outcome;
    try {
      outcome =
          jobExecutions.recordCollecting(
              new JobExecutionIdentity(
                  correlationId,
                  command.tenant(),
                  command.collector(),
                  command.target().sourceUnit(),
                  command.period()),
              clock.instant());
    } catch (RuntimeException e) {
      LOG.error("Could not record the start of collection", e);
      return new Result.Failed<>(FailureCategory.DATA_STORE_UNAVAILABLE);
    }
    if (!(outcome instanceof CollectingOutcome.Started started)) {
      return new Result.Rejected<>(
          RejectionCategory.CORRELATION_ID_CONFLICT, "correlationId belongs to another work item");
    }

    Result<Void> result;
    try {
      result = collectAndHandOver(command, correlationId, started.alreadyCollected());
    } catch (RuntimeException e) {
      LOG.error("Collection failed unexpectedly", e);
      result = new Result.Failed<>(FailureCategory.UNEXPECTED);
    }
    recordFailure(result, correlationId);
    return result;
  }

  // @spec JOB-REC-005, JOB-REC-006, JOB-REC-007, JOB-REC-012, JOB-REC-013, JOB-REC-014
  private Result<Void> collectAndHandOver(
      IngestCommand command, CorrelationId correlationId, boolean alreadyCollected) {
    if (!alreadyCollected) {
      Result<Void> collected = handler.collect(command);
      if (!(collected instanceof Result.Ok<Void>)) {
        return collected;
      }
      try {
        jobExecutions.recordCollected(correlationId, clock.instant());
      } catch (RuntimeException e) {
        LOG.error("Could not record the collection", e);
        return new Result.Failed<>(FailureCategory.DATA_STORE_UNAVAILABLE);
      }
    }

    Result<AggregateWorkItem> handOver = handler.aggregateWorkItem(command, correlationId);
    if (handOver instanceof Result.Failed<AggregateWorkItem> failed) {
      return new Result.Failed<>(failed.category());
    }
    if (handOver instanceof Result.Rejected<AggregateWorkItem> rejected) {
      return new Result.Rejected<>(rejected.category(), rejected.detail());
    }
    try {
      publisher.publish(((Result.Ok<AggregateWorkItem>) handOver).value());
    } catch (WorkItemPublishException e) {
      LOG.error("Could not publish the aggregate work item", e);
      return new Result.Failed<>(FailureCategory.HANDOVER_FAILED);
    }
    return Result.ok();
  }

  // @spec JOB-REC-008, JOB-REC-009, JOB-REC-010
  private void recordFailure(Result<Void> result, CorrelationId correlationId) {
    try {
      if (result instanceof Result.Failed<Void>) {
        jobExecutions.recordCollectionFailed(correlationId, clock.instant());
      } else if (result instanceof Result.Rejected<Void>) {
        jobExecutions.recordCollectionRejected(correlationId, clock.instant());
      }
    } catch (RuntimeException e) {
      LOG.error("Could not record the collection's failure", e);
    }
  }
}
