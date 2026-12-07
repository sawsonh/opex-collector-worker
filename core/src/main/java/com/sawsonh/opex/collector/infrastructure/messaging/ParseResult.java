package com.sawsonh.opex.collector.infrastructure.messaging;

/** Either a parsed value or a rejection. */
public sealed interface ParseResult<T> {

  /** A successfully parsed value. */
  record Parsed<T>(T value) implements ParseResult<T> {}

  /** A rejection with its category and detail. */
  record Rejected<T>(Rejection rejection) implements ParseResult<T> {}
}
