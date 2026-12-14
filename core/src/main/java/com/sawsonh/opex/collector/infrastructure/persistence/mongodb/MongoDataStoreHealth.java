package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.infrastructure.persistence.DataStoreHealth;
import org.bson.Document;

/** Pings the configured database. */
public final class MongoDataStoreHealth implements DataStoreHealth {

  private final MongoClientHolder holder;

  public MongoDataStoreHealth(MongoClientHolder holder) {
    this.holder = holder;
  }

  // @spec PER-HLT-001
  @Override
  public void checkHealth() {
    MongoErrors.translating(() -> holder.database().runCommand(new Document("ping", 1)));
  }
}
