package com.sawsonh.opex.collector.application.port.in;

import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.TenantId;

/** A validated ingest work item, in domain types only. */
public record IngestCommand(
    TenantId tenant, Collector collector, Period period, SourceTarget target) {}
