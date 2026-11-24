package com.sawsonh.opex.collector.application.execution;

import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import java.time.Clock;

/** Records a collection in job executions around a collector's handler, then hands over. */
public final class RecordingCollectionHandler implements IngestHandler {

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

  @Override
  public Result<Void> handle(IngestCommand command, CorrelationId correlationId) {
    throw new UnsupportedOperationException("not implemented");
  }
}
