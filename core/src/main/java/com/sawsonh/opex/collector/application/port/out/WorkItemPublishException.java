package com.sawsonh.opex.collector.application.port.out;

/** A work item couldn't be sent. */
public final class WorkItemPublishException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public WorkItemPublishException(String message, Throwable cause) {
    super(message, cause);
  }
}
