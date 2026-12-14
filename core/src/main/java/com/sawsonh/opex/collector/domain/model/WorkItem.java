package com.sawsonh.opex.collector.domain.model;

/** A unit of work published to a queue. */
public sealed interface WorkItem permits IngestWorkItem, AggregateWorkItem {
  TenantId tenant();

  Collector collector();

  Period period();

  SourceTarget target();

  CorrelationId correlationId();
}
