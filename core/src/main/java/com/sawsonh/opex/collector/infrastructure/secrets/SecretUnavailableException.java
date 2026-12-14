package com.sawsonh.opex.collector.infrastructure.secrets;

/**
 * A secret could not be read or does not have the requested form. Names the secret, never a value.
 */
public class SecretUnavailableException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public SecretUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
