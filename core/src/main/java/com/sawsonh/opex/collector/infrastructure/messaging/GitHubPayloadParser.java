package com.sawsonh.opex.collector.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.sawsonh.opex.collector.domain.model.SourceTarget;

/** Parses {@code GitHubIngestPayload}. */
public final class GitHubPayloadParser implements CollectorPayloadParser {

  @Override
  public ParseResult<SourceTarget> parse(JsonNode payload) {
    throw new UnsupportedOperationException("not implemented");
  }
}
