package com.sawsonh.opex.collector.application.execution;

import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.CorrelationId;

/** One collector's collection: pull, curate and store a range, then build the hand-over. */
public interface CollectionHandler {
  Result<Void> collect(IngestCommand command);

  Result<AggregateWorkItem> aggregateWorkItem(IngestCommand command, CorrelationId correlationId);
}
