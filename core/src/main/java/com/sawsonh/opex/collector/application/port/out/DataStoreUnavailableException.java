package com.sawsonh.opex.collector.application.port.out;

/** The data store couldn't be reached; callers treat it as transient. */
public final class DataStoreUnavailableException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public DataStoreUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
