package com.sawsonh.opex.collector.application.usecase;

import com.sawsonh.opex.collector.application.port.in.FanOutFailedException;
import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.out.ConfiguredSourceUnit;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.SourceConfigRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Fan-out: publishes one ingest work item per configured source unit that still needs collecting.
 */
public final class FanOutService implements FanOutUseCase {

  private static final Logger LOG = LoggerFactory.getLogger(FanOutService.class);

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

  // @spec FAN-001, FAN-003, FAN-010, FAN-011, FAN-012
  // @spec FAN-ERR-001, FAN-ERR-002, FAN-ERR-004, FAN-ERR-005, FAN-LOG-002
  @Override
  public void run() {
    SortedMap<TenantId, SortedMap<Collector, SortedMap<SourceUnit, SourceTarget>>> tenants =
        configuredByTenant();
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);

    int published = 0;
    int failed = 0;
    int skipped = 0;
    for (var tenant : tenants.entrySet()) {
      List<IngestWorkItem> items;
      try {
        items = workItems(tenant.getKey(), tenant.getValue(), today);
      } catch (RuntimeException e) {
        LOG.error(
            "Skipped tenant {}: its job executions can't be read", tenant.getKey().value(), e);
        skipped++;
        continue;
      }
      int failedToSend = publish(items);
      failed += failedToSend;
      published += items.size() - failedToSend;
    }

    int sourceUnits =
        tenants.values().stream().flatMap(c -> c.values().stream()).mapToInt(Map::size).sum();
    LOG.info(
        "Fan-out finished: tenantsRead={} sourceUnitsConfigured={} itemsPublished={}"
            + " itemsFailed={} tenantsSkipped={}",
        tenants.size(),
        sourceUnits,
        published,
        failed,
        skipped);
    if (published == 0 && failed + skipped > 0) {
      throw new FanOutFailedException("fan-out published nothing because of failures", null);
    }
  }

  /** Every configured source unit in publishing order, keeping the first of any duplicates. */
  // @spec FAN-002
  private SortedMap<TenantId, SortedMap<Collector, SortedMap<SourceUnit, SourceTarget>>>
      configuredByTenant() {
    SortedMap<TenantId, SortedMap<Collector, SortedMap<SourceUnit, SourceTarget>>> tenants =
        new TreeMap<>(Comparator.comparing(TenantId::value));
    for (ConfiguredSourceUnit unit : sourceConfig.configuredSourceUnits()) {
      tenants
          .computeIfAbsent(
              unit.tenant(), t -> new TreeMap<>(Comparator.comparing(Collector::value)))
          .computeIfAbsent(
              unit.collector(), c -> new TreeMap<>(Comparator.comparing(SourceUnit::key)))
          .putIfAbsent(unit.target().sourceUnit(), unit.target());
    }
    return tenants;
  }

  // @spec FAN-004, FAN-005, FAN-006, FAN-007, FAN-008, FAN-009
  private List<IngestWorkItem> workItems(
      TenantId tenant,
      SortedMap<Collector, SortedMap<SourceUnit, SourceTarget>> collectors,
      LocalDate today) {
    LocalDate yesterday = today.minusDays(1);
    LocalDate windowStart = today.minusDays(recoveryWindowDays);
    List<IngestWorkItem> items = new ArrayList<>();
    collectors.forEach(
        (collector, units) -> {
          Map<SourceUnit, LocalDate> collected =
              jobExecutions.latestCollectedPeriodEnds(
                  tenant, collector, Set.copyOf(units.keySet()));
          units.forEach(
              (unit, target) -> {
                LocalDate latestEnd = collected.get(unit);
                LocalDate start =
                    latestEnd == null || latestEnd.plusDays(1).isBefore(windowStart)
                        ? windowStart
                        : latestEnd.plusDays(1);
                if (!start.isAfter(yesterday)) {
                  items.add(
                      new IngestWorkItem(
                          tenant,
                          collector,
                          new Period(start, yesterday),
                          target,
                          new CorrelationId(correlationIds.get())));
                }
              });
        });
    return items;
  }

  /** Publishes the items and returns how many failed to send. */
  // @spec FAN-ERR-003, FAN-LOG-001
  private int publish(List<IngestWorkItem> items) {
    if (items.isEmpty()) {
      return 0;
    }
    Set<WorkItem> failed = new HashSet<>(publisher.publishAll(items));
    for (IngestWorkItem item : items) {
      withLoggingContext(
          item,
          () -> {
            if (failed.contains(item)) {
              LOG.error("Ingest work item failed to send");
            } else {
              LOG.info("Ingest work item published");
            }
          });
    }
    return failed.size();
  }

  private static void withLoggingContext(IngestWorkItem item, Runnable log) {
    Map<String, String> fields =
        Map.of(
            "tenantId", item.tenant().value(),
            "correlationId", item.correlationId().toString(),
            "collector", item.collector().value(),
            "sourceUnit", item.target().sourceUnit().key(),
            "periodStart", item.period().start().toString(),
            "periodEnd", item.period().end().toString());
    fields.forEach(MDC::put);
    try {
      log.run();
    } finally {
      fields.keySet().forEach(MDC::remove);
    }
  }
}
