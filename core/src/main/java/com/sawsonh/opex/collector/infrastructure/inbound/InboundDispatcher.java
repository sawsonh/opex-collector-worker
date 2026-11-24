package com.sawsonh.opex.collector.infrastructure.inbound;

import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.infrastructure.messaging.IngestMessageParser;
import com.sawsonh.opex.collector.infrastructure.persistence.DataStoreHealth;
import java.util.Map;
import java.util.function.Supplier;

/** The host-neutral front door: schedule tick, work item and health check. */
public final class InboundDispatcher {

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

  public void scheduleTick() {
    throw new UnsupportedOperationException("not implemented");
  }

  public WorkItemOutcome workItem(WorkItemDelivery delivery) {
    throw new UnsupportedOperationException("not implemented");
  }

  public HealthReport healthCheck() {
    throw new UnsupportedOperationException("not implemented");
  }
}
