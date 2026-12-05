package com.sawsonh.opex.collector.application.port.in;

/** The result of a collection step: a value, a transient failure, or a permanent rejection. */
public sealed interface Result<T> {

  /** Success, with a value (or {@code null} when there is none). */
  record Ok<T>(T value) implements Result<T> {}

  /** A transient failure; the queue retries the work item. */
  record Failed<T>(FailureCategory category) implements Result<T> {}

  /** A permanent failure; the detail names the rule, never a value. */
  record Rejected<T>(RejectionCategory category, String detail) implements Result<T> {}

  static <T> Result<T> ok(T value) {
    return new Ok<>(value);
  }

  static Result<Void> ok() {
    return new Ok<>(null);
  }
}
