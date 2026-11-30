package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.application.port.out.ConfiguredSourceUnit;
import com.sawsonh.opex.collector.application.port.out.SourceConfigRepository;
import java.util.List;

/** Reads {@code tenant_configurations}; never writes it. */
public final class MongoSourceConfigRepository implements SourceConfigRepository {

  private final MongoClientHolder holder;

  public MongoSourceConfigRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  @Override
  public List<ConfiguredSourceUnit> configuredSourceUnits() {
    throw new UnsupportedOperationException("not implemented");
  }
}
