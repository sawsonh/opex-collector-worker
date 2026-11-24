package com.sawsonh.opex.collector.application.port.in;

import com.sawsonh.opex.collector.domain.model.CorrelationId;

/** Handles one validated ingest work item for one collector. */
public interface IngestHandler {
  Result<Void> handle(IngestCommand command, CorrelationId correlationId);
}
