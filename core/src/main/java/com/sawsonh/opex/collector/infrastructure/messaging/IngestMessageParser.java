package com.sawsonh.opex.collector.infrastructure.messaging;

import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.infrastructure.messaging.dto.IngestEnvelope;
import java.time.Clock;
import java.util.Map;

/** Turns a raw ingest message body into an {@link IngestCommand} or a {@link Rejection}. */
public final class IngestMessageParser {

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
  public ParseResult<IngestEnvelope> readEnvelope(String body) {
    throw new UnsupportedOperationException("not implemented");
  }

  /** Step 2: validates the envelope, in the order tenant, job type, collector, period, payload. */
  public ParseResult<IngestCommand> toCommand(IngestEnvelope envelope) {
    throw new UnsupportedOperationException("not implemented");
  }
}
