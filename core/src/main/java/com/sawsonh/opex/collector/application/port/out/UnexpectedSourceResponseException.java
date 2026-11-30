package com.sawsonh.opex.collector.application.port.out;

/** The source answered with a shape the adapter does not expect. */
public class UnexpectedSourceResponseException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public UnexpectedSourceResponseException(String message, Throwable cause) {
    super(message, cause);
  }
}
