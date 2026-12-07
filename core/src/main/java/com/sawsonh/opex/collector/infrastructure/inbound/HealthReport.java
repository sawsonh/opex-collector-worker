package com.sawsonh.opex.collector.infrastructure.inbound;

import java.util.Map;

/** The health check's report, for example {@code {"status": "UP", "checks": {...}}}. */
public record HealthReport(String status, Map<String, String> checks) {}
