package com.sawsonh.opex.collector.application.port.out;

/** The source kept rate-limiting, or its budget is spent. */
public class SourceRateLimitedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public SourceRateLimitedException(String message, Throwable cause) {
    super(message, cause);
  }
}
