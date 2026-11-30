package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.infrastructure.persistence.DataStoreHealth;

/** Pings the configured database. */
public final class MongoDataStoreHealth implements DataStoreHealth {

  private final MongoClientHolder holder;

  public MongoDataStoreHealth(MongoClientHolder holder) {
    this.holder = holder;
  }

  @Override
  public void checkHealth() {
    throw new UnsupportedOperationException("not implemented");
  }
}
