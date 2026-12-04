package com.sawsonh.opex.collector.infrastructure.messaging;

import static com.sawsonh.opex.collector.infrastructure.messaging.StrictJson.field;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Turns a raw ingest message body into an {@link IngestCommand} or a {@link Rejection}. */
public final class IngestMessageParser {

  private static final Pattern ISO_DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

  private final Map<String, CollectorPayloadParser> payloadParsers;
  private final Clock clock;
  private final int recoveryWindowDays;

  public IngestMessageParser(
      Map<String, CollectorPayloadParser> payloadParsers, Clock clock, int recoveryWindowDays) {
    this.payloadParsers = Map.copyOf(payloadParsers);
    this.clock = clock;
    this.recoveryWindowDays = recoveryWindowDays;
  }

  /** Step 1: reads the body as an envelope, or rejects it with {@code ENVELOPE_UNPARSEABLE}. */
  // @spec MSG-ENV-001, MSG-ENV-002, MSG-ENV-003, MSG-ENV-004, MSG-ENV-005
  public ParseResult<IngestEnvelope> readEnvelope(String body) {
    Optional<ObjectNode> json = StrictJson.object(body);
    if (json.isEmpty()) {
      return rejected(RejectionCategory.ENVELOPE_UNPARSEABLE, "body is not a JSON object");
    }
    ObjectNode node = json.get();
    return new ParseResult.Parsed<>(
        new IngestEnvelope(
            field(node, "tenantId"),
            field(node, "correlationId"),
            field(node, "collector"),
            field(node, "jobType"),
            field(node, "payloadString"),
            field(node, "periodStart"),
            field(node, "periodEnd")));
  }

  /** Step 2: validates the envelope, in the order tenant, job type, collector, period, payload. */
  // @spec MSG-ENV-006, MSG-ENV-007, MSG-ENV-008, MSG-ENV-009, MSG-ENV-010, MSG-ENV-011
  // @spec MSG-ENV-012, MSG-ENV-013, MSG-ENV-014, MSG-ENV-015, MSG-ENV-016, MSG-ENV-017
  // @spec MSG-ENV-018
  public ParseResult<IngestCommand> toCommand(IngestEnvelope envelope) {
    String tenantId = envelope.rawTenantId().orElse(null);
    if (!TenantId.isValid(tenantId)) {
      return rejected(RejectionCategory.INVALID_TENANT, "tenantId");
    }
    if (!"ingest".equals(text(envelope.jobType()))) {
      return rejected(RejectionCategory.WRONG_JOB_TYPE, "jobType");
    }
    Optional<Collector> collector = collector(text(envelope.collector()));
    if (collector.isEmpty()) {
      return rejected(RejectionCategory.UNKNOWN_COLLECTOR, "collector");
    }

    LocalDate start = date(envelope.periodStart());
    if (start == null) {
      return rejected(RejectionCategory.INVALID_PERIOD, "periodStart");
    }
    LocalDate end = date(envelope.periodEnd());
    if (end == null) {
      return rejected(RejectionCategory.INVALID_PERIOD, "periodEnd");
    }
    if (end.isBefore(start)) {
      return rejected(RejectionCategory.INVALID_PERIOD, "periodEnd before periodStart");
    }
    if (!end.isBefore(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC))) {
      return rejected(RejectionCategory.INVALID_PERIOD, "periodEnd not before today");
    }
    Period period = new Period(start, end);
    if (period.days() > recoveryWindowDays) {
      return rejected(RejectionCategory.INVALID_PERIOD, "period longer than the recovery window");
    }

    Optional<ObjectNode> payload = StrictJson.object(text(envelope.payloadString()));
    if (payload.isEmpty()) {
      return rejected(RejectionCategory.INVALID_PAYLOAD, "payloadString");
    }
    ParseResult<SourceTarget> target =
        payloadParsers.get(collector.get().value()).parse(payload.get());
    if (target instanceof ParseResult.Rejected<SourceTarget> rejected) {
      return new ParseResult.Rejected<>(rejected.rejection());
    }
    return new ParseResult.Parsed<>(
        new IngestCommand(
            TenantId.parse(tenantId),
            collector.get(),
            period,
            ((ParseResult.Parsed<SourceTarget>) target).value()));
  }

  private Optional<Collector> collector(String value) {
    return Arrays.stream(Collector.values())
        .filter(c -> c.value().equals(value) && payloadParsers.containsKey(value))
        .findFirst();
  }

  private static String text(JsonNode node) {
    return node == null ? null : node.textValue();
  }

  private static LocalDate date(JsonNode node) {
    String value = text(node);
    if (value == null || !ISO_DATE.matcher(value).matches()) {
      return null;
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeException e) {
      return null;
    }
  }

  private static <T> ParseResult<T> rejected(RejectionCategory category, String detail) {
    return new ParseResult.Rejected<>(new Rejection(category, detail));
  }
}
