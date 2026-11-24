package com.sawsonh.opex.collector.application.usecase;

import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.SourceConfigRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Fan-out: publishes one ingest work item per configured source unit that still needs collecting.
 */
public final class FanOutService implements FanOutUseCase {

  private final SourceConfigRepository sourceConfig;
  private final JobExecutionRepository jobExecutions;
  private final WorkItemPublisher publisher;
  private final Clock clock;
  private final int recoveryWindowDays;
  private final Supplier<UUID> correlationIds;

  public FanOutService(
      SourceConfigRepository sourceConfig,
      JobExecutionRepository jobExecutions,
      WorkItemPublisher publisher,
      Clock clock,
      int recoveryWindowDays,
      Supplier<UUID> correlationIds) {
    this.sourceConfig = sourceConfig;
    this.jobExecutions = jobExecutions;
    this.publisher = publisher;
    this.clock = clock;
    this.recoveryWindowDays = recoveryWindowDays;
    this.correlationIds = correlationIds;
  }

  @Override
  public void run() {
    throw new UnsupportedOperationException("not implemented");
  }
}
