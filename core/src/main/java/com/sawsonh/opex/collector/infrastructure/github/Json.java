package com.sawsonh.opex.collector.infrastructure.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.sawsonh.opex.collector.application.port.out.UnexpectedSourceResponseException;
import java.time.DateTimeException;
import java.time.Instant;

/** Reads fields of a GitHub response, failing on any other shape without quoting the response. */
// @spec GHI-ERR-003
final class Json {

  private Json() {}

  static JsonNode object(JsonNode parent, String field) {
    return require(parent.path(field), field, parent.path(field).isObject());
  }

  static JsonNode array(JsonNode parent, String field) {
    return require(parent.path(field), field, parent.path(field).isArray());
  }

  static String text(JsonNode parent, String field) {
    return require(parent.path(field), field, parent.path(field).isTextual()).textValue();
  }

  static int integer(JsonNode parent, String field) {
    return require(parent.path(field), field, parent.path(field).canConvertToInt()).intValue();
  }

  static boolean flag(JsonNode parent, String field) {
    return require(parent.path(field), field, parent.path(field).isBoolean()).booleanValue();
  }

  static Instant instant(JsonNode parent, String field) {
    try {
      return Instant.parse(text(parent, field));
    } catch (DateTimeException e) {
      throw unexpected(field);
    }
  }

  static boolean isNull(JsonNode node) {
    return node.isNull() || node.isMissingNode();
  }

  static UnexpectedSourceResponseException unexpected(String field) {
    return new UnexpectedSourceResponseException("unexpected GitHub response: " + field, null);
  }

  private static JsonNode require(JsonNode node, String field, boolean valid) {
    if (!valid) {
      throw unexpected(field);
    }
    return node;
  }
}
