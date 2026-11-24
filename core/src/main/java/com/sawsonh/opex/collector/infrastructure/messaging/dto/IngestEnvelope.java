package com.sawsonh.opex.collector.infrastructure.messaging.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

/**
 * The ingest envelope as read, before validation. Each field is the raw JSON value, or null when
 * absent or JSON {@code null}.
 */
public record IngestEnvelope(
    JsonNode tenantId,
    JsonNode correlationId,
    JsonNode collector,
    JsonNode jobType,
    JsonNode payloadString,
    JsonNode periodStart,
    JsonNode periodEnd) {

  /** The raw {@code tenantId}, when it is a string. */
  public Optional<String> rawTenantId() {
    throw new UnsupportedOperationException("not implemented");
  }

  /** The raw {@code correlationId}, when it is a string. */
  public Optional<String> rawCorrelationId() {
    throw new UnsupportedOperationException("not implemented");
  }
}
