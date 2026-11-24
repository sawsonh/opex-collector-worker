package com.sawsonh.opex.collector.domain.model;

/** An ingest work item, published by fan-out; the target is as the tenant configured it. */
public record IngestWorkItem(
    TenantId tenant,
    Collector collector,
    Period period,
    SourceTarget target,
    CorrelationId correlationId)
    implements WorkItem {}
