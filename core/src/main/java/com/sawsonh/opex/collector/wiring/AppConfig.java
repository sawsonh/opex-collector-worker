package com.sawsonh.opex.collector.wiring;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;

/** The typed, validated core configuration for the active profile. */
public record AppConfig(
    Profile profile,
    int recoveryWindowDays,
    Duration retryBaseDelay,
    Duration retryMaxDelay,
    int retryMaxAttempts,
    URI githubApiBaseUrl) {

  /**
   * Loads {@code config/application-<profile>.yaml} from the classpath for {@code OPEX_PROFILE}.
   */
  public static AppConfig load(Map<String, String> environment) {
    throw new UnsupportedOperationException("not implemented");
  }

  /** As {@link #load(Map)}, reading files through {@code resources} (null when missing). */
  static AppConfig load(Map<String, String> environment, Function<String, InputStream> resources) {
    throw new UnsupportedOperationException("not implemented");
  }
}
