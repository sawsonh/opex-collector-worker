package com.sawsonh.opex.collector.infrastructure.inbound;

import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.infrastructure.messaging.IngestEnvelope;
import com.sawsonh.opex.collector.infrastructure.messaging.IngestMessageParser;
import com.sawsonh.opex.collector.infrastructure.messaging.ParseResult;
import com.sawsonh.opex.collector.infrastructure.messaging.Rejection;
import com.sawsonh.opex.collector.infrastructure.persistence.DataStoreHealth;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** The host-neutral front door: schedule tick, work item and health check. */
public final class InboundDispatcher {

  private static final Logger LOG = LoggerFactory.getLogger(InboundDispatcher.class);
  private static final String MESSAGE_ID = "messageId";
  private static final String TENANT_ID = "tenantId";
  private static final String CORRELATION_ID = "correlationId";
  private static final Pattern CANONICAL_UUID =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

  private final IngestMessageParser parser;
  private final Map<Collector, IngestHandler> handlers;
  private final FanOutUseCase fanOut;
  private final Supplier<?> githubToken;
  private final Supplier<?> mongoSettings;
  private final DataStoreHealth dataStoreHealth;
  private final RetryPolicy retryPolicy;

  public InboundDispatcher(
      IngestMessageParser parser,
      Map<Collector, IngestHandler> handlers,
      FanOutUseCase fanOut,
      Supplier<?> githubToken,
      Supplier<?> mongoSettings,
      DataStoreHealth dataStoreHealth,
      RetryPolicy retryPolicy) {
    this.parser = parser;
    this.handlers = Map.copyOf(handlers);
    this.fanOut = fanOut;
    this.githubToken = githubToken;
    this.mongoSettings = mongoSettings;
    this.dataStoreHealth = dataStoreHealth;
    this.retryPolicy = retryPolicy;
  }

  // @spec INB-OP-001
  public void scheduleTick() {
    fanOut.run();
  }

  /** Handles one work item; never throws. */
  // @spec INB-OP-002, INB-WI-001, INB-WI-010, INB-WI-011, INB-WI-012
  public WorkItemOutcome workItem(WorkItemDelivery delivery) {
    MDC.put(MESSAGE_ID, delivery.messageId());
    try {
      WorkItemOutcome outcome;
      try {
        outcome = process(delivery);
      } catch (RuntimeException e) {
        LOG.error("Work item failed unexpectedly", e);
        outcome = new WorkItemOutcome.Failed(FailureCategory.UNEXPECTED);
      }
      if (outcome instanceof WorkItemOutcome.Failed failed) {
        LOG.warn("Work item failed: {}, attempt {}", failed.category(), delivery.attempt());
        setRetryDelay(delivery);
      } else if (outcome instanceof WorkItemOutcome.Rejected rejected) {
        LOG.warn("Work item rejected: {} ({})", rejected.category(), rejected.detail());
      } else {
        LOG.info("Work item succeeded");
      }
      return outcome;
    } finally {
      MDC.remove(MESSAGE_ID);
      MDC.remove(TENANT_ID);
      MDC.remove(CORRELATION_ID);
    }
  }

  // @spec INB-WI-002, INB-WI-003, INB-WI-004, INB-WI-005, INB-WI-006, INB-OUT-001, INB-OUT-002
  private WorkItemOutcome process(WorkItemDelivery delivery) {
    ParseResult<IngestEnvelope> read = parser.readEnvelope(delivery.body());
    if (read instanceof ParseResult.Rejected<IngestEnvelope> rejected) {
      return rejected(rejected.rejection(), null);
    }
    IngestEnvelope envelope = ((ParseResult.Parsed<IngestEnvelope>) read).value();

    CorrelationId correlationId = correlationId(envelope, delivery.messageId());
    MDC.put(CORRELATION_ID, correlationId.toString());
    envelope
        .rawTenantId()
        .filter(TenantId::isValid)
        .ifPresent(id -> MDC.put(TENANT_ID, TenantId.parse(id).value()));

    ParseResult<IngestCommand> mapped = parser.toCommand(envelope);
    if (mapped instanceof ParseResult.Rejected<IngestCommand> rejected) {
      return rejected(rejected.rejection(), correlationId);
    }
    IngestCommand command = ((ParseResult.Parsed<IngestCommand>) mapped).value();
    IngestHandler handler = handlers.get(command.collector());
    if (handler == null) {
      return rejected(
          new Rejection(RejectionCategory.UNKNOWN_COLLECTOR, "collector"), correlationId);
    }
    return outcome(handler.handle(command, correlationId), correlationId);
  }

  // @spec INB-WI-007, INB-WI-008, INB-WI-009
  private static WorkItemOutcome outcome(Result<Void> result, CorrelationId correlationId) {
    if (result instanceof Result.Failed<Void> failed) {
      return new WorkItemOutcome.Failed(failed.category());
    }
    if (result instanceof Result.Rejected<Void> rejected) {
      return new WorkItemOutcome.Rejected(rejected.category(), rejected.detail(), correlationId);
    }
    if (result instanceof Result.Ok<Void>) {
      return new WorkItemOutcome.Succeeded();
    }
    throw new IllegalStateException("handler returned no result");
  }

  private static WorkItemOutcome rejected(Rejection rejection, CorrelationId correlationId) {
    return new WorkItemOutcome.Rejected(rejection.category(), rejection.detail(), correlationId);
  }

  // @spec INB-CID-001, INB-CID-002, INB-CID-003, INB-CID-004
  private static CorrelationId correlationId(IngestEnvelope envelope, String messageId) {
    String raw = envelope.rawCorrelationId().orElse(null);
    if (raw != null && CANONICAL_UUID.matcher(raw).matches()) {
      return new CorrelationId(UUID.fromString(raw));
    }
    boolean absentOrEmpty = envelope.correlationId() == null || "".equals(raw);
    if (!absentOrEmpty) {
      LOG.warn("correlationId is not a UUID; replaced with one derived from the message ID");
    }
    return new CorrelationId(
        UUID.nameUUIDFromBytes(("opex-correlation:" + messageId).getBytes(StandardCharsets.UTF_8)));
  }

  // @spec INB-RTY-001, INB-RTY-002, INB-RTY-003
  private void setRetryDelay(WorkItemDelivery delivery) {
    try {
      delivery.lease().setRetryDelay(retryPolicy.delayFor(delivery.attempt()));
    } catch (RuntimeException e) {
      LOG.warn("Could not set the retry delay; the visibility timeout applies", e);
    }
  }

  // @spec INB-OP-003, INB-OP-004, INB-OP-005, INB-OP-006
  public HealthReport healthCheck() {
    check(
        "secrets",
        () -> {
          githubToken.get();
          mongoSettings.get();
        });
    check("dataStore", dataStoreHealth::checkHealth);
    // Reaching this point at all proves the configuration resolved.
    return new HealthReport("UP", Map.of("config", "UP", "secrets", "UP", "dataStore", "UP"));
  }

  private static void check(String name, Runnable step) {
    try {
      step.run();
    } catch (RuntimeException e) {
      LOG.error("Health check failed: {}", name, e);
      throw new HealthCheckFailedException("HEALTH_CHECK_FAILED:" + name, e);
    }
  }
}
