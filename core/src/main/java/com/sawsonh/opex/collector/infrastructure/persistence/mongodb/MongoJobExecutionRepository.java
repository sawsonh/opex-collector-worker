package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

/** Job executions in {@code job_executions}, with atomic forward-only updates. */
public final class MongoJobExecutionRepository implements JobExecutionRepository {

  private final MongoClientHolder holder;

  public MongoJobExecutionRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  @Override
  public CollectingOutcome recordCollecting(JobExecutionIdentity identity, Instant now) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public void recordCollected(CorrelationId correlationId, Instant now) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public void recordCollectionFailed(CorrelationId correlationId, Instant now) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public void recordCollectionRejected(CorrelationId correlationId, Instant now) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public Map<SourceUnit, LocalDate> latestCollectedPeriodEnds(
      TenantId tenant, Collector collector, Set<SourceUnit> sourceUnits) {
    throw new UnsupportedOperationException("not implemented");
  }
}
