package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;

/** What a job execution is about, written once on create. */
public record JobExecutionIdentity(
    CorrelationId correlationId,
    TenantId tenant,
    Collector collector,
    SourceUnit sourceUnit,
    Period period) {}
