package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.WorkItem;
import java.util.List;

/** Publishes work items; the implementation chooses the queue by job type. */
public interface WorkItemPublisher {

  /** Publishes one item; throws {@link WorkItemPublishException} if it couldn't be sent. */
  void publish(WorkItem item);

  /**
   * Publishes the items in order and returns those that failed to send. Never throws for a send
   * failure.
   */
  List<WorkItem> publishAll(List<? extends WorkItem> items);
}
