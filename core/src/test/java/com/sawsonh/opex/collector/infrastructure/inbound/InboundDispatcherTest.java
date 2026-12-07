package com.sawsonh.opex.collector.infrastructure.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.infrastructure.messaging.GitHubPayloadParser;
import com.sawsonh.opex.collector.infrastructure.messaging.IngestMessageParser;
import com.sawsonh.opex.collector.infrastructure.persistence.DataStoreHealth;
import com.sawsonh.opex.collector.testing.LogCapture;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;

class InboundDispatcherTest {

  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC);
  static final ObjectMapper JSON = new ObjectMapper();
  static final String MESSAGE_ID = "059f36b4-87a3-44ab-83d2-661975830a7d";
  static final String CORRELATION = "5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13";
  static final RetryPolicy RETRY =
      new RetryPolicy(Duration.ofMinutes(1), Duration.ofMinutes(15), 4);

  @RegisterExtension final LogCapture logs = new LogCapture();

  final IngestHandler handler = mock(IngestHandler.class);
  final FanOutUseCase fanOut = mock(FanOutUseCase.class);
  final DataStoreHealth dataStoreHealth = mock(DataStoreHealth.class);
  final WorkItemLease lease = mock(WorkItemLease.class);
  Supplier<?> githubToken = () -> "token";
  Supplier<?> mongoSettings = () -> "settings";

  InboundDispatcher dispatcher() {
    IngestMessageParser parser =
        new IngestMessageParser(Map.of("github", new GitHubPayloadParser()), CLOCK, 7);
    return new InboundDispatcher(
        parser,
        Map.of(Collector.GITHUB, handler),
        fanOut,
        () -> githubToken.get(),
        () -> mongoSettings.get(),
        dataStoreHealth,
        RETRY);
  }

  static String body(Consumer<ObjectNode> change) {
    ObjectNode node = JSON.createObjectNode();
    node.put("tenantId", "6B0480D6E2F81B78584BC4D6");
    node.put("correlationId", CORRELATION);
    node.put("collector", "github");
    node.put("jobType", "ingest");
    node.put("payloadString", "{\"repoUrl\": \"https://github.com/Acme/Widgets\"}");
    node.put("periodStart", "2026-11-23");
    node.put("periodEnd", "2026-11-23");
    change.accept(node);
    return node.toString();
  }

  WorkItemOutcome dispatch(String body) {
    return dispatch(body, 1);
  }

  WorkItemOutcome dispatch(String body, int attempt) {
    return dispatcher().workItem(new WorkItemDelivery(body, MESSAGE_ID, attempt, lease));
  }

  static CorrelationId derived(String messageId) {
    return new CorrelationId(
        UUID.nameUUIDFromBytes(("opex-correlation:" + messageId).getBytes(StandardCharsets.UTF_8)));
  }

  @Nested
  class Operations {

    // @spec INB-OP-001
    @Test
    void scheduleTickRunsFanOutAndLetsExceptionsPropagate() {
      dispatcher().scheduleTick();
      verify(fanOut).run();

      doThrow(new IllegalStateException("boom")).when(fanOut).run();
      assertThatThrownBy(() -> dispatcher().scheduleTick()).hasMessage("boom");
    }

    // @spec INB-OP-002, INB-WI-010
    @Test
    void workItemNeverThrowsAndMapsExceptionsToUnexpected() {
      when(handler.handle(any(), any())).thenThrow(new IllegalStateException("bug"));
      assertThat(dispatch(body(n -> {})))
          .isEqualTo(new WorkItemOutcome.Failed(FailureCategory.UNEXPECTED));
    }

    // @spec INB-OP-003, INB-OP-004
    @Test
    void healthCheckResolvesSecretsThenPingsTheStore() {
      List<String> calls = new ArrayList<>();
      githubToken = () -> calls.add("token");
      mongoSettings = () -> calls.add("mongo");
      InboundDispatcher dispatcher = dispatcher();
      // The ping must come after both secrets are resolved.
      org.mockito.Mockito.doAnswer(
              invocation -> {
                assertThat(calls).containsExactlyInAnyOrder("token", "mongo");
                return null;
              })
          .when(dataStoreHealth)
          .checkHealth();

      HealthReport report = dispatcher.healthCheck();

      verify(dataStoreHealth).checkHealth();
      assertThat(report)
          .isEqualTo(
              new HealthReport("UP", Map.of("config", "UP", "secrets", "UP", "dataStore", "UP")));
    }

    // @spec INB-OP-005
    @Test
    void aFailedHealthCheckNamesTheCheckButNoSecret() {
      githubToken =
          () -> {
            throw new IllegalStateException("cannot read secret");
          };
      assertThatThrownBy(() -> dispatcher().healthCheck())
          .hasMessageContaining("secrets")
          .hasMessageNotContaining("token");

      githubToken = () -> "token";
      doThrow(new IllegalStateException("timed out")).when(dataStoreHealth).checkHealth();
      assertThatThrownBy(() -> dispatcher().healthCheck()).hasMessageContaining("dataStore");
    }

    // @spec INB-OP-006
    @Test
    void healthCheckTouchesNoDataAndNoSource() {
      dispatcher().healthCheck();
      verifyNoInteractions(handler, fanOut);
    }
  }

  @Nested
  class WorkItemFlow {

    // @spec INB-WI-001, INB-WI-004
    @Test
    void setsTheLoggingContextForTheHandler() {
      Map<String, String> seen = new HashMap<>();
      when(handler.handle(any(), any()))
          .thenAnswer(
              invocation -> {
                seen.putAll(MDC.getCopyOfContextMap());
                return Result.ok();
              });

      dispatch(body(n -> {}));

      assertThat(seen)
          .containsEntry("messageId", MESSAGE_ID)
          .containsEntry("correlationId", CORRELATION)
          .containsEntry("tenantId", "6b0480d6e2f81b78584bc4d6");
    }

    // @spec INB-WI-004
    @Test
    void neverPutsAnInvalidTenantInTheLoggingContext() {
      dispatch(body(n -> n.put("tenantId", "not-a-tenant")));
      assertThat(logs.everything()).doesNotContain("not-a-tenant");
    }

    // @spec INB-WI-002
    @Test
    void rejectsAnUnparseableEnvelopeWithoutACorrelationId() {
      WorkItemOutcome outcome = dispatch("not json");
      assertThat(outcome).isInstanceOf(WorkItemOutcome.Rejected.class);
      WorkItemOutcome.Rejected rejected = (WorkItemOutcome.Rejected) outcome;
      assertThat(rejected.category()).isEqualTo(RejectionCategory.ENVELOPE_UNPARSEABLE);
      assertThat(rejected.correlationId()).isNull();
      verifyNoInteractions(handler);
    }

    // @spec INB-WI-003, INB-WI-005, INB-WI-012, INB-OUT-002
    @Test
    void rejectsAnInvalidCommandWithItsDetailAndCorrelationId() {
      WorkItemOutcome outcome = dispatch(body(n -> n.put("jobType", "aggregate")));
      assertThat(outcome).isInstanceOf(WorkItemOutcome.Rejected.class);
      WorkItemOutcome.Rejected rejected = (WorkItemOutcome.Rejected) outcome;
      assertThat(rejected.category()).isEqualTo(RejectionCategory.WRONG_JOB_TYPE);
      assertThat(rejected.detail()).contains("jobType");
      assertThat(rejected.correlationId())
          .isEqualTo(new CorrelationId(UUID.fromString(CORRELATION)));
      verifyNoInteractions(handler);
    }

    // @spec INB-WI-006
    @Test
    void routesTheCommandToTheCollectorsHandler() {
      when(handler.handle(any(), any())).thenReturn(Result.ok());
      dispatch(body(n -> {}));
      verify(handler)
          .handle(
              org.mockito.ArgumentMatchers.argThat(
                  (IngestCommand c) ->
                      c.collector() == Collector.GITHUB
                          && c.target().equals(new Repo("Acme", "Widgets"))),
              org.mockito.ArgumentMatchers.eq(new CorrelationId(UUID.fromString(CORRELATION))));
    }

    // @spec INB-WI-007
    @Test
    void successBecomesSucceeded() {
      when(handler.handle(any(), any())).thenReturn(Result.ok());
      assertThat(dispatch(body(n -> {}))).isEqualTo(new WorkItemOutcome.Succeeded());
      verifyNoInteractions(lease);
    }

    // @spec INB-WI-008
    @Test
    void aTransientFailureBecomesFailedWithItsCategory() {
      when(handler.handle(any(), any()))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_RATE_LIMITED));
      assertThat(dispatch(body(n -> {})))
          .isEqualTo(new WorkItemOutcome.Failed(FailureCategory.SOURCE_RATE_LIMITED));
    }

    // @spec INB-WI-009, INB-OUT-002
    @Test
    void aPermanentFailureBecomesRejectedWithDetailAndCorrelationId() {
      when(handler.handle(any(), any()))
          .thenReturn(
              new Result.Rejected<>(
                  RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name"));
      assertThat(dispatch(body(n -> {})))
          .isEqualTo(
              new WorkItemOutcome.Rejected(
                  RejectionCategory.SOURCE_UNIT_MOVED,
                  "renamed to another name",
                  new CorrelationId(UUID.fromString(CORRELATION))));
      verifyNoInteractions(lease);
    }

    // @spec INB-WI-011
    @Test
    void clearsTheLoggingContextWhateverTheOutcome() {
      MDC.clear();
      when(handler.handle(any(), any())).thenThrow(new IllegalStateException("bug"));
      dispatch(body(n -> {}));
      assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();

      dispatch("not json");
      assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }
  }

  @Nested
  class CorrelationIds {

    CorrelationId resolvedFor(String body) {
      List<CorrelationId> seen = new ArrayList<>();
      when(handler.handle(any(), any()))
          .thenAnswer(
              invocation -> {
                seen.add(invocation.getArgument(1));
                return Result.ok();
              });
      dispatch(body);
      assertThat(seen).hasSize(1);
      return seen.get(0);
    }

    // @spec INB-CID-001
    @Test
    void usesAUuidInCanonicalLowercase() {
      CorrelationId id = resolvedFor(body(n -> n.put("correlationId", CORRELATION.toUpperCase())));
      assertThat(id.toString()).isEqualTo(CORRELATION);
    }

    // @spec INB-CID-002
    @Test
    void derivesFromTheMessageIdWhenAbsentOrEmpty() {
      assertThat(resolvedFor(body(n -> n.remove("correlationId")))).isEqualTo(derived(MESSAGE_ID));
    }

    // @spec INB-CID-002
    @Test
    void derivesFromTheMessageIdWhenEmpty() {
      assertThat(resolvedFor(body(n -> n.put("correlationId", "")))).isEqualTo(derived(MESSAGE_ID));
    }

    // @spec INB-CID-003
    @Test
    void replacesANonUuidWithOneWarningThatHidesTheValue() {
      CorrelationId id = resolvedFor(body(n -> n.put("correlationId", "order-12345")));
      assertThat(id).isEqualTo(derived(MESSAGE_ID));
      assertThat(logs.at(Level.WARN)).hasSize(1);
      assertThat(logs.everything()).doesNotContain("order-12345");
    }
  }

  @Nested
  class RetryDelay {

    // @spec INB-RTY-001, INB-RTY-002
    @ParameterizedTest
    @CsvSource({"1, PT1M", "2, PT2M", "3, PT4M", "4, PT0S", "5, PT0S"})
    void setsTheDelayForTheAttemptBeforeReturningFailed(int attempt, Duration delay) {
      when(handler.handle(any(), any()))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_UNAVAILABLE));
      assertThat(dispatch(body(n -> {}), attempt)).isInstanceOf(WorkItemOutcome.Failed.class);
      verify(lease).setRetryDelay(delay);
    }

    // @spec INB-RTY-001
    @Test
    void capsTheDelay() {
      RetryPolicy policy = new RetryPolicy(Duration.ofMinutes(10), Duration.ofMinutes(15), 4);
      assertThat(policy.delayFor(2)).isEqualTo(Duration.ofMinutes(15));
      assertThat(policy.delayFor(3)).isEqualTo(Duration.ofMinutes(15));
    }

    // @spec INB-RTY-003
    @Test
    void stillFailsWhenTheDelayCantBeSet() {
      when(handler.handle(any(), any()))
          .thenReturn(new Result.Failed<>(FailureCategory.SOURCE_UNAVAILABLE));
      doThrow(new IllegalStateException("receipt expired")).when(lease).setRetryDelay(any());
      assertThat(dispatch(body(n -> {})))
          .isEqualTo(new WorkItemOutcome.Failed(FailureCategory.SOURCE_UNAVAILABLE));
      assertThat(logs.at(Level.WARN)).isNotEmpty();
    }

    // @spec INB-RTY-001
    @Test
    void setsNoDelayForARejection() {
      dispatch("not json");
      verify(lease, never()).setRetryDelay(any());
    }
  }

  @Nested
  class Categories {

    // @spec INB-OUT-001, INB-OUT-003
    @Test
    void theCategoriesAreExactlyTheDesignedValues() {
      assertThat(EnumSet.allOf(FailureCategory.class))
          .extracting(Enum::name)
          .containsExactlyInAnyOrder(
              "UNEXPECTED",
              "DATA_STORE_UNAVAILABLE",
              "HANDOVER_FAILED",
              "SOURCE_RATE_LIMITED",
              "SOURCE_UNAVAILABLE",
              "SOURCE_AUTH_FAILED");
      assertThat(EnumSet.allOf(RejectionCategory.class))
          .extracting(Enum::name)
          .containsExactlyInAnyOrder(
              "ENVELOPE_UNPARSEABLE",
              "INVALID_TENANT",
              "WRONG_JOB_TYPE",
              "UNKNOWN_COLLECTOR",
              "INVALID_PERIOD",
              "INVALID_PAYLOAD",
              "CORRELATION_ID_CONFLICT",
              "SOURCE_UNIT_NOT_FOUND",
              "SOURCE_UNIT_MOVED",
              "SEARCH_LIMIT_EXCEEDED");
    }
  }
}
