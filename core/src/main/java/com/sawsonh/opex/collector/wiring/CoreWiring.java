package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.messaging.CollectorPayloadParser;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.time.Clock;
import java.util.Map;

/** The host-neutral composition root. Building it does no I/O. */
public final class CoreWiring {

  public CoreWiring(
      AppConfig config,
      SecretProvider secrets,
      String mongoSecretName,
      String githubTokenSecretName,
      WorkItemPublisher publisher,
      Clock clock) {
    throw new UnsupportedOperationException("not implemented");
  }

  public InboundDispatcher dispatcher() {
    throw new UnsupportedOperationException("not implemented");
  }

  Map<String, CollectorPayloadParser> payloadParsers() {
    throw new UnsupportedOperationException("not implemented");
  }

  Map<Collector, IngestHandler> handlers() {
    throw new UnsupportedOperationException("not implemented");
  }
}
