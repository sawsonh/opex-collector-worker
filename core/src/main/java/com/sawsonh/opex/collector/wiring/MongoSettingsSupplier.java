package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoConnectionSettings;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.util.Map;
import java.util.function.Supplier;

/** Reads and checks the MongoDB secret on first use; remembers success, retries after failure. */
public final class MongoSettingsSupplier implements Supplier<MongoConnectionSettings> {

  private final Supplier<MongoConnectionSettings> settings;

  public MongoSettingsSupplier(SecretProvider secrets, String secretName) {
    this.settings = new Memoized<>(() -> read(secrets.keyValues(secretName)));
  }

  @Override
  public MongoConnectionSettings get() {
    return settings.get();
  }

  // @spec CFG-SEC-003
  private static MongoConnectionSettings read(Map<String, String> secret) {
    return new MongoConnectionSettings(
        required(secret, "mongodb-uri"),
        required(secret, "mongodb-user"),
        required(secret, "mongodb-pass"),
        required(secret, "mongodb-database"));
  }

  private static String required(Map<String, String> secret, String key) {
    String value = secret.get(key);
    if (value == null || value.isBlank()) {
      throw new ConfigurationException("the MongoDB secret has no " + key, null);
    }
    return value;
  }
}
