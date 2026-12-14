package com.sawsonh.opex.collector.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.sawsonh.opex.collector.domain.model.SourceTarget;

/** Parses one collector's payload object into its target. */
public interface CollectorPayloadParser {

  /** Parses the payload object; rejections use {@code INVALID_PAYLOAD}. */
  ParseResult<SourceTarget> parse(JsonNode payload);
}
