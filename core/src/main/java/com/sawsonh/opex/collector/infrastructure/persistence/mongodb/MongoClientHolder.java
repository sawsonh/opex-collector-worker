package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import java.util.function.Supplier;

/** Creates the one MongoClient on first use and binds it to the configured database. */
public final class MongoClientHolder {

  private final Supplier<MongoConnectionSettings> settings;

  public MongoClientHolder(Supplier<MongoConnectionSettings> settings) {
    this.settings = settings;
  }

  public MongoClient client() {
    throw new UnsupportedOperationException("not implemented");
  }

  /** The database named by {@code mongodb-database}. */
  public MongoDatabase database() {
    throw new UnsupportedOperationException("not implemented");
  }

  /** The driver settings for {@code settings}. */
  static MongoClientSettings clientSettings(MongoConnectionSettings settings) {
    throw new UnsupportedOperationException("not implemented");
  }
}
