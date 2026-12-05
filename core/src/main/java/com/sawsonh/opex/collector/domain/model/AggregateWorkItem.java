package com.sawsonh.opex.collector.domain.model;

/** The aggregate work item chained after a successful ingest; the target is in canonical casing. */
public record AggregateWorkItem(
    TenantId tenant,
    Collector collector,
    Period period,
    SourceTarget target,
    CorrelationId correlationId)
    implements WorkItem {}
