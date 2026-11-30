package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoConnectionSettings;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.util.function.Supplier;

/** Reads and checks the MongoDB secret on first use; remembers success, retries after failure. */
public final class MongoSettingsSupplier implements Supplier<MongoConnectionSettings> {

  private final SecretProvider secrets;
  private final String secretName;

  public MongoSettingsSupplier(SecretProvider secrets, String secretName) {
    this.secrets = secrets;
    this.secretName = secretName;
  }

  @Override
  public MongoConnectionSettings get() {
    throw new UnsupportedOperationException("not implemented");
  }
}
