package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.TenantId;

/** One configured source unit of one tenant, with its target as the tenant configured it. */
public record ConfiguredSourceUnit(TenantId tenant, Collector collector, SourceTarget target) {}
