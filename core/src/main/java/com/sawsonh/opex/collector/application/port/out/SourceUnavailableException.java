package com.sawsonh.opex.collector.application.port.out;

/** The source timed out, refused the connection or failed on its side. */
public class SourceUnavailableException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public SourceUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
