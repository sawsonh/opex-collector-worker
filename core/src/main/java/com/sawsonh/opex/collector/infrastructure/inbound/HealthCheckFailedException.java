package com.sawsonh.opex.collector.infrastructure.inbound;

/** A failed health check; the message is a reason code, never a secret. */
public final class HealthCheckFailedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public HealthCheckFailedException(String reasonCode, Throwable cause) {
    super(reasonCode, cause);
  }
}
