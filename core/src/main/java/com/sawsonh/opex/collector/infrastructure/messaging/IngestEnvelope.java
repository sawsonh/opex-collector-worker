package com.sawsonh.opex.collector.infrastructure.messaging;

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
    return text(tenantId);
  }

  /** The raw {@code correlationId}, when it is a string. */
  public Optional<String> rawCorrelationId() {
    return text(correlationId);
  }

  private static Optional<String> text(JsonNode node) {
    return node != null && node.isTextual() ? Optional.of(node.textValue()) : Optional.empty();
  }
}
