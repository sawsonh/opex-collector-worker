package com.sawsonh.opex.collector.wiring;

/** A missing or invalid setting. Names the setting, never its value. */
public class ConfigurationException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public ConfigurationException(String message, Throwable cause) {
    super(message, cause);
  }
}
