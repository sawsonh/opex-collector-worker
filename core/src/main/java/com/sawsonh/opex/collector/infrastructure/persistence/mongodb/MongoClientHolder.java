package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Creates the one MongoClient on first use and binds it to the configured database. */
public final class MongoClientHolder {

  private record Connection(MongoClient client, MongoDatabase database) {}

  private final Supplier<MongoConnectionSettings> settings;
  private Connection connection;

  public MongoClientHolder(Supplier<MongoConnectionSettings> settings) {
    this.settings = settings;
  }

  public MongoClient client() {
    return connection().client();
  }

  /** The database named by {@code mongodb-database}. */
  public MongoDatabase database() {
    return connection().database();
  }

  // @spec PER-CON-001, PER-CON-004
  private synchronized Connection connection() {
    if (connection == null) {
      MongoConnectionSettings current = settings.get();
      MongoClient client = MongoClients.create(clientSettings(current));
      connection = new Connection(client, client.getDatabase(current.database()));
    }
    return connection;
  }

  /** The driver settings for {@code settings}. */
  // @spec PER-CON-002, PER-CON-003
  static MongoClientSettings clientSettings(MongoConnectionSettings settings) {
    return MongoClientSettings.builder()
        .applyConnectionString(connectionString(settings.uri()))
        .credential(
            MongoCredential.createCredential(
                settings.user(), "admin", settings.password().toCharArray()))
        .applicationName("opex-collector-worker")
        .applyToConnectionPoolSettings(
            pool -> pool.maxSize(2).minSize(0).maxConnectionIdleTime(60, TimeUnit.SECONDS))
        .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(5, TimeUnit.SECONDS))
        .applyToSocketSettings(
            socket -> socket.connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS))
        .retryReads(true)
        .retryWrites(true)
        .build();
  }

  private static ConnectionString connectionString(String uri) {
    try {
      return new ConnectionString(uri);
    } catch (IllegalArgumentException e) {
      // The cause could quote the URI, so it's left out.
      throw new IllegalStateException("mongodb-uri is not a valid connection string");
    }
  }
}
