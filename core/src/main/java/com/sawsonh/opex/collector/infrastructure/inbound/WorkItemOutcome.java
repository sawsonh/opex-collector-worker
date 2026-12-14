package com.sawsonh.opex.collector.infrastructure.inbound;

import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.domain.model.CorrelationId;

/** What the host does with a work item. */
public sealed interface WorkItemOutcome {

  record Succeeded() implements WorkItemOutcome {}

  record Failed(FailureCategory category) implements WorkItemOutcome {}

  /** The detail and correlation ID may be null (no detail; envelope unparseable). */
  record Rejected(RejectionCategory category, String detail, CorrelationId correlationId)
      implements WorkItemOutcome {}
}
