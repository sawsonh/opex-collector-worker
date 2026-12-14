package com.sawsonh.opex.collector.application.port.in;

/** A fan-out run that published nothing because of failures. */
public final class FanOutFailedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public FanOutFailedException(String message, Throwable cause) {
    super(message, cause);
  }
}
