package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

/**
 * The shared job execution records. Store failures surface as {@link
 * DataStoreUnavailableException}.
 */
public interface JobExecutionRepository {
  CollectingOutcome recordCollecting(JobExecutionIdentity identity, Instant now);

  void recordCollected(CorrelationId correlationId, Instant now);

  void recordCollectionFailed(CorrelationId correlationId, Instant now);

  void recordCollectionRejected(CorrelationId correlationId, Instant now);

  Map<SourceUnit, LocalDate> latestCollectedPeriodEnds(
      TenantId tenant, Collector collector, Set<SourceUnit> sourceUnits);
}
