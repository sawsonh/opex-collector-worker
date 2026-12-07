package com.sawsonh.opex.collector.application.port.out;

/** The source refused the credentials. */
public class SourceAuthFailedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public SourceAuthFailedException(String message, Throwable cause) {
    super(message, cause);
  }
}
