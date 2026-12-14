package com.sawsonh.opex.collector.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublishException;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class RecordingCollectionHandlerTest {

  static final Instant NOW = Instant.parse("2026-11-24T02:00:07Z");
  static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final Period PERIOD =
      new Period(LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-23"));
  static final CorrelationId ID =
      new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));
  static final IngestCommand COMMAND =
      new IngestCommand(TENANT, Collector.GITHUB, PERIOD, new Repo("Acme", "Widgets"));
  static final AggregateWorkItem AGGREGATE =
      new AggregateWorkItem(TENANT, Collector.GITHUB, PERIOD, new Repo("Acme", "Widgets"), ID);

  final CollectionHandler handler = mock(CollectionHandler.class);
  final JobExecutionRepository jobExecutions = mock(JobExecutionRepository.class);
  final WorkItemPublisher publisher = mock(WorkItemPublisher.class);
  final RecordingCollectionHandler recorder =
      new RecordingCollectionHandler(handler, jobExecutions, publisher, CLOCK);

  @BeforeEach
  void happyPath() {
    when(jobExecutions.recordCollecting(any(), any()))
        .thenReturn(new CollectingOutcome.Started(false));
    when(handler.collect(COMMAND)).thenReturn(Result.ok());
    when(handler.aggregateWorkItem(COMMAND, ID)).thenReturn(Result.ok(AGGREGATE));
  }

  @Nested
  class Starting {

    // @spec JOB-REC-002, JOB-REC-011
    @Test
    void recordsCollectingFirstWithTheChainsIdentity() {
      recorder.handle(COMMAND, ID);
      InOrder order = inOrder(jobExecutions, handler);
      order
          .verify(jobExecutions)
          .recordCollecting(
              new JobExecutionIdentity(
                  ID, TENANT, Collector.GITHUB, new SourceUnit("acme/widgets"), PERIOD),
              NOW);
      order.verify(handler).collect(COMMAND);
    }

    // @spec JOB-REC-003
    @Test
    void failsWithoutDoingAnythingElseWhenTheStartCantBeRecorded() {
      when(jobExecutions.recordCollecting(any(), any()))
          .thenThrow(new DataStoreUnavailableException("down", null));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.DATA_STORE_UNAVAILABLE));
      verifyNoInteractions(handler, publisher);
      verify(jobExecutions, never()).recordCollectionFailed(any(), any());
    }

    // @spec JOB-REC-004
    @Test
    void rejectsAConflictingCorrelationIdAndLeavesTheDocumentAlone() {
      when(jobExecutions.recordCollecting(any(), any()))
          .thenReturn(new CollectingOutcome.Conflict());
      Result<Void> result = recorder.handle(COMMAND, ID);
      assertThat(result).isInstanceOf(Result.Rejected.class);
      assertThat(((Result.Rejected<Void>) result).category())
          .isEqualTo(RejectionCategory.CORRELATION_ID_CONFLICT);
      verifyNoInteractions(handler, publisher);
      verify(jobExecutions, never()).recordCollectionRejected(any(), any());
    }
  }

  @Nested
  class CollectingAndHandingOver {

    // @spec JOB-REC-006, JOB-REC-007
    @Test
    void recordsCollectedBeforeHandingOver() {
      assertThat(recorder.handle(COMMAND, ID)).isEqualTo(Result.ok());
      InOrder order = inOrder(handler, jobExecutions, publisher);
      order.verify(handler).collect(COMMAND);
      order.verify(jobExecutions).recordCollected(ID, NOW);
      order.verify(handler).aggregateWorkItem(COMMAND, ID);
      order.verify(publisher).publish(AGGREGATE);
    }

    // @spec JOB-REC-005
    @Test
    void skipsCollectionWhenAlreadyCollected() {
      when(jobExecutions.recordCollecting(any(), any()))
          .thenReturn(new CollectingOutcome.Started(true));
      assertThat(recorder.handle(COMMAND, ID)).isEqualTo(Result.ok());
      verify(handler, never()).collect(any());
      verify(jobExecutions, never()).recordCollected(any(), any());
      verify(publisher).publish(AGGREGATE);
    }
  }

  @Nested
  class Failures {

    // @spec JOB-REC-008
    @Test
    void recordsATransientCollectionFailure() {
      when(handler.collect(COMMAND))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_UNAVAILABLE));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_UNAVAILABLE));
      verify(jobExecutions).recordCollectionFailed(ID, NOW);
      verifyNoInteractions(publisher);
    }

    // @spec JOB-REC-008
    @Test
    void recordsATransientHandOverFailure() {
      when(handler.aggregateWorkItem(COMMAND, ID))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_RATE_LIMITED));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_RATE_LIMITED));
      verify(jobExecutions).recordCollectionFailed(ID, NOW);
    }

    // @spec JOB-REC-009
    @Test
    void recordsAPermanentCollectionFailure() {
      when(handler.collect(COMMAND))
          .thenReturn(
              new Result.Rejected<>(
                  RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found"));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(
              new Result.Rejected<Void>(
                  RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found"));
      verify(jobExecutions).recordCollectionRejected(ID, NOW);
    }

    // @spec JOB-REC-009
    @Test
    void recordsAPermanentHandOverFailure() {
      when(jobExecutions.recordCollecting(any(), any()))
          .thenReturn(new CollectingOutcome.Started(true));
      when(handler.aggregateWorkItem(COMMAND, ID))
          .thenReturn(
              new Result.Rejected<>(
                  RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name"));
      assertThat(recorder.handle(COMMAND, ID)).isInstanceOf(Result.Rejected.class);
      verify(jobExecutions).recordCollectionRejected(ID, NOW);
      verifyNoInteractions(publisher);
    }

    // @spec JOB-REC-010
    @Test
    void returnsTheOriginalResultWhenRecordingTheFailureFails() {
      when(handler.collect(COMMAND))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_UNAVAILABLE));
      doThrow(new DataStoreUnavailableException("down", null))
          .when(jobExecutions)
          .recordCollectionFailed(any(), any());
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_UNAVAILABLE));
    }

    // @spec JOB-REC-012
    @Test
    void failsWithoutHandingOverWhenCollectedCantBeRecorded() {
      doThrow(new DataStoreUnavailableException("down", null))
          .when(jobExecutions)
          .recordCollected(any(), any());
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.DATA_STORE_UNAVAILABLE));
      verify(jobExecutions).recordCollectionFailed(ID, NOW);
      verify(handler, never()).aggregateWorkItem(any(), any());
      verifyNoInteractions(publisher);
    }

    // @spec JOB-REC-013
    @Test
    void aFailedPublishIsAHandOverFailure() {
      doThrow(new WorkItemPublishException("queue down", null)).when(publisher).publish(any());
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.HANDOVER_FAILED));
      verify(jobExecutions).recordCollectionFailed(ID, NOW);
    }

    // @spec JOB-REC-014
    @Test
    void catchesAnyOtherExceptionAsUnexpected() {
      when(handler.collect(COMMAND)).thenThrow(new IllegalStateException("bug"));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.UNEXPECTED));
      verify(jobExecutions).recordCollectionFailed(ID, NOW);

      doReturn(Result.ok()).when(handler).collect(COMMAND);
      when(handler.aggregateWorkItem(COMMAND, ID)).thenThrow(new IllegalStateException("bug"));
      assertThat(recorder.handle(COMMAND, ID))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.UNEXPECTED));
    }
  }
}
