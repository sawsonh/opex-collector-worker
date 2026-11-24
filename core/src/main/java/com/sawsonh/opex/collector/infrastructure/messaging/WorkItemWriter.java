package com.sawsonh.opex.collector.infrastructure.messaging;

import com.sawsonh.opex.collector.domain.model.WorkItem;

/** Writes a domain work item as a message body. */
public final class WorkItemWriter {

  /** The JSON message body for {@code item}. */
  public String write(WorkItem item) {
    throw new UnsupportedOperationException("not implemented");
  }
}
