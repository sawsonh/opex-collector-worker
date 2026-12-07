package com.sawsonh.opex.collector.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.sawsonh.opex.collector.application.port.in.FanOutFailedException;
import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.ConfiguredSourceUnit;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.SourceConfigRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.testing.LogCapture;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class FanOutServiceTest {

  /** Today is 2026-11-24: yesterday is 2026-11-23, and the 7-day window starts 2026-11-17. */
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T02:00:00Z"), ZoneOffset.UTC);

  static final LocalDate YESTERDAY = LocalDate.parse("2026-11-23");
  static final LocalDate WINDOW_START = LocalDate.parse("2026-11-17");

  static final TenantId ALPHA = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final TenantId BETA = new TenantId("7c1591e7f3a92c89695cd5e7");

  @RegisterExtension final LogCapture logs = new LogCapture();

  final List<String> events = new ArrayList<>();
  final List<ConfiguredSourceUnit> configured = new ArrayList<>();
  final Map<String, LocalDate> collected = new HashMap<>();
  final Set<TenantId> unreadable = new HashSet<>();
  Predicate<WorkItem> failsToSend = item -> false;
  RuntimeException configFailure;
  final List<WorkItem> published = new ArrayList<>();
  final AtomicInteger ids = new AtomicInteger();

  final SourceConfigRepository sourceConfig =
      () -> {
        if (configFailure != null) {
          throw configFailure;
        }
        return List.copyOf(configured);
      };

  final JobExecutionRepository jobExecutions =
      new JobExecutionRepository() {
        @Override
        public Map<SourceUnit, LocalDate> latestCollectedPeriodEnds(
            TenantId tenant, Collector collector, Set<SourceUnit> sourceUnits) {
          events.add("read " + tenant.value());
          if (unreadable.contains(tenant)) {
            throw new DataStoreUnavailableException("down", null);
          }
          Map<SourceUnit, LocalDate> result = new HashMap<>();
          for (SourceUnit unit : sourceUnits) {
            LocalDate end = collected.get(tenant.value() + "|" + unit.key());
            if (end != null) {
              result.put(unit, end);
            }
          }
          return result;
        }

        @Override
        public CollectingOutcome recordCollecting(JobExecutionIdentity identity, Instant now) {
          throw new AssertionError("fan-out records nothing");
        }

        @Override
        public void recordCollected(CorrelationId correlationId, Instant now) {
          throw new AssertionError("fan-out records nothing");
        }

        @Override
        public void recordCollectionFailed(CorrelationId correlationId, Instant now) {
          throw new AssertionError("fan-out records nothing");
        }

        @Override
        public void recordCollectionRejected(CorrelationId correlationId, Instant now) {
          throw new AssertionError("fan-out records nothing");
        }
      };

  final WorkItemPublisher publisher =
      new WorkItemPublisher() {
        @Override
        public void publish(WorkItem item) {
          throw new AssertionError("fan-out publishes in batches");
        }

        @Override
        public List<WorkItem> publishAll(List<? extends WorkItem> items) {
          List<WorkItem> failed = new ArrayList<>();
          for (WorkItem item : items) {
            events.add("publish " + item.tenant().value() + " " + item.target().sourceUnit().key());
            if (failsToSend.test(item)) {
              failed.add(item);
            } else {
              published.add(item);
            }
          }
          return failed;
        }
      };

  FanOutService fanOut() {
    return new FanOutService(
        sourceConfig, jobExecutions, publisher, CLOCK, 7, () -> new UUID(0, ids.incrementAndGet()));
  }

  void configure(TenantId tenant, String owner, String name) {
    configured.add(new ConfiguredSourceUnit(tenant, Collector.GITHUB, new Repo(owner, name)));
  }

  void collectedUpTo(TenantId tenant, String unit, String periodEnd) {
    collected.put(tenant.value() + "|" + unit, LocalDate.parse(periodEnd));
  }

  IngestWorkItem only() {
    assertThat(published).hasSize(1);
    return (IngestWorkItem) published.get(0);
  }

  @Nested
  class ChoosingRanges {

    // @spec FAN-001, FAN-003, FAN-005
    @Test
    void aNewSourceUnitGetsTheWholeWindow() {
      configure(ALPHA, "acme", "widgets");
      fanOut().run();
      assertThat(only().period()).isEqualTo(new Period(WINDOW_START, YESTERDAY));
    }

    // @spec FAN-004, FAN-007
    @Test
    void aHealthySourceUnitGetsTheDayAfterItsLatestCollectedEnd() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-11-22");
      fanOut().run();
      assertThat(only().period()).isEqualTo(new Period(YESTERDAY, YESTERDAY));
    }

    // @spec FAN-007
    @Test
    void aGapFoldsIntoOneRange() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-11-19");
      fanOut().run();
      assertThat(only().period()).isEqualTo(new Period(LocalDate.parse("2026-11-20"), YESTERDAY));
    }

    // @spec FAN-007
    @Test
    void aRangeStartingExactlyAtTheWindowIsKept() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-11-16");
      fanOut().run();
      assertThat(only().period()).isEqualTo(new Period(WINDOW_START, YESTERDAY));
    }

    // @spec FAN-006
    @Test
    void anOldEndIsCappedAtTheWindowStart() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-10-01");
      fanOut().run();
      assertThat(only().period()).isEqualTo(new Period(WINDOW_START, YESTERDAY));
    }

    // @spec FAN-008
    @Test
    void publishesNothingForASourceUnitCollectedUpToYesterday() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-11-23");
      fanOut().run();
      assertThat(published).isEmpty();
    }

    // @spec FAN-002
    @Test
    void publishesADuplicatedRepoOnceWithTheFirstTarget() {
      configure(ALPHA, "Acme", "Widgets");
      configure(ALPHA, "acme", "widgets");
      fanOut().run();
      assertThat(only().target()).isEqualTo(new Repo("Acme", "Widgets"));
    }
  }

  @Nested
  class Publishing {

    // @spec FAN-009
    @Test
    void buildsEachItemWithItsOwnNewCorrelationId() {
      configure(ALPHA, "acme", "widgets");
      configure(ALPHA, "acme", "gadgets");
      FanOutService fanOut = fanOut();
      assertThat(ids.get()).as("no ID generated before the run").isZero();
      fanOut.run();
      assertThat(published).extracting(WorkItem::correlationId).doesNotHaveDuplicates().hasSize(2);
      IngestWorkItem item = (IngestWorkItem) published.get(0);
      assertThat(item.tenant()).isEqualTo(ALPHA);
      assertThat(item.collector()).isEqualTo(Collector.GITHUB);
    }

    // @spec FAN-010
    @Test
    void publishesInTenantCollectorAndSourceUnitOrder() {
      configure(BETA, "zeta", "one");
      configure(ALPHA, "acme", "widgets");
      configure(ALPHA, "acme", "gadgets");
      fanOut().run();
      assertThat(published)
          .extracting(i -> i.tenant().value() + " " + i.target().sourceUnit().key())
          .containsExactly(
              ALPHA.value() + " acme/gadgets",
              ALPHA.value() + " acme/widgets",
              BETA.value() + " zeta/one");
    }

    // @spec FAN-011
    @Test
    void finishesOneTenantBeforeReadingTheNext() {
      configure(ALPHA, "acme", "widgets");
      configure(BETA, "zeta", "one");
      fanOut().run();
      assertThat(events)
          .containsExactly(
              "read " + ALPHA.value(),
              "publish " + ALPHA.value() + " acme/widgets",
              "read " + BETA.value(),
              "publish " + BETA.value() + " zeta/one");
    }

    // @spec FAN-012
    @Test
    void neverPublishesAnItemTwice() {
      configure(ALPHA, "acme", "widgets");
      configure(ALPHA, "acme", "gadgets");
      failsToSend = item -> item.target().sourceUnit().key().equals("acme/gadgets");
      fanOut().run();
      assertThat(events.stream().filter(e -> e.startsWith("publish"))).hasSize(2);
    }
  }

  @Nested
  class Failures {

    // @spec FAN-ERR-001
    @Test
    void failsTheRunWhenTheConfigurationCantBeRead() {
      configFailure = new DataStoreUnavailableException("down", null);
      assertThatThrownBy(() -> fanOut().run()).isSameAs(configFailure);
      assertThat(published).isEmpty();
    }

    // @spec FAN-ERR-002
    @Test
    void skipsATenantWhoseJobExecutionsCantBeRead() {
      configure(ALPHA, "acme", "widgets");
      configure(BETA, "zeta", "one");
      unreadable.add(ALPHA);
      fanOut().run();
      assertThat(published).extracting(WorkItem::tenant).containsExactly(BETA);
      assertThat(logs.at(Level.ERROR))
          .anyMatch(
              e ->
                  e.getFormattedMessage().contains(ALPHA.value())
                      || ALPHA.value().equals(e.getMDCPropertyMap().get("tenantId")));
    }

    // @spec FAN-ERR-003
    @Test
    void logsEachItemThatFailedToSend() {
      configure(ALPHA, "acme", "widgets");
      configure(ALPHA, "acme", "gadgets");
      failsToSend = item -> item.target().sourceUnit().key().equals("acme/gadgets");
      fanOut().run();
      List<ILoggingEvent> errors = logs.at(Level.ERROR);
      assertThat(errors).hasSize(1);
      Map<String, String> mdc = errors.get(0).getMDCPropertyMap();
      assertThat(mdc)
          .containsEntry("tenantId", ALPHA.value())
          .containsEntry("sourceUnit", "acme/gadgets")
          .containsEntry("periodStart", WINDOW_START.toString())
          .containsEntry("periodEnd", YESTERDAY.toString())
          .containsKey("correlationId");
    }

    // @spec FAN-ERR-004
    @Test
    void failsTheRunWhenEveryTenantWasSkipped() {
      configure(ALPHA, "acme", "widgets");
      unreadable.add(ALPHA);
      assertThatThrownBy(() -> fanOut().run()).isInstanceOf(FanOutFailedException.class);
    }

    // @spec FAN-ERR-004
    @Test
    void failsTheRunWhenEveryItemFailedToSend() {
      configure(ALPHA, "acme", "widgets");
      failsToSend = item -> true;
      assertThatThrownBy(() -> fanOut().run()).isInstanceOf(FanOutFailedException.class);
    }

    // @spec FAN-ERR-005
    @Test
    void returnsNormallyAfterAPartialSuccess() {
      configure(ALPHA, "acme", "widgets");
      configure(BETA, "zeta", "one");
      unreadable.add(BETA);
      fanOut().run();
      assertThat(published).hasSize(1);
    }

    // @spec FAN-ERR-005
    @Test
    void returnsNormallyWithNothingToPublish() {
      configure(ALPHA, "acme", "widgets");
      collectedUpTo(ALPHA, "acme/widgets", "2026-11-23");
      fanOut().run();
      assertThat(published).isEmpty();

      configured.clear();
      fanOut().run();
      assertThat(published).isEmpty();
    }
  }

  @Nested
  class Logging {

    // @spec FAN-LOG-001
    @Test
    void logsEachPublishedItemWithStructuredFields() {
      configure(ALPHA, "acme", "widgets");
      fanOut().run();
      List<ILoggingEvent> lines =
          logs.at(Level.INFO).stream()
              .filter(e -> e.getMDCPropertyMap().containsKey("correlationId"))
              .toList();
      assertThat(lines).hasSize(1);
      assertThat(lines.get(0).getMDCPropertyMap())
          .containsEntry("tenantId", ALPHA.value())
          .containsEntry("correlationId", only().correlationId().toString())
          .containsEntry("collector", "github")
          .containsEntry("sourceUnit", "acme/widgets")
          .containsEntry("periodStart", WINDOW_START.toString())
          .containsEntry("periodEnd", YESTERDAY.toString());
      assertThat(org.slf4j.MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    // @spec FAN-LOG-002
    @Test
    void logsOneSummaryLine() {
      configure(ALPHA, "acme", "widgets");
      configure(ALPHA, "acme", "gadgets");
      configure(BETA, "zeta", "one");
      unreadable.add(BETA);
      failsToSend = item -> item.target().sourceUnit().key().equals("acme/gadgets");
      fanOut().run();
      List<String> summaries =
          logs.at(Level.INFO).stream()
              .map(ILoggingEvent::getFormattedMessage)
              .filter(m -> m.contains("tenantsRead="))
              .toList();
      assertThat(summaries).hasSize(1);
      assertThat(summaries.get(0))
          .contains("tenantsRead=2")
          .contains("sourceUnitsConfigured=3")
          .contains("itemsPublished=1")
          .contains("itemsFailed=1")
          .contains("tenantsSkipped=1");
    }
  }
}
