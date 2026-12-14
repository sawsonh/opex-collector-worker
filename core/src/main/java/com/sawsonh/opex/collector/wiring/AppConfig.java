package com.sawsonh.opex.collector.wiring;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** The typed, validated core configuration for the active profile. */
public record AppConfig(
    Profile profile,
    int recoveryWindowDays,
    Duration retryBaseDelay,
    Duration retryMaxDelay,
    int retryMaxAttempts,
    URI githubApiBaseUrl) {

  private static final String RECOVERY_WINDOW = "workItem.recoveryWindowDays";
  private static final String BASE_DELAY = "retry.baseDelay";
  private static final String MAX_DELAY = "retry.maxDelay";
  private static final String MAX_ATTEMPTS = "retry.maxAttempts";
  private static final String API_BASE_URL = "github.apiBaseUrl";

  /**
   * Loads {@code config/application-<profile>.yaml} from the classpath for {@code OPEX_PROFILE}.
   */
  public static AppConfig load(Map<String, String> environment) {
    return load(environment, AppConfig.class.getClassLoader()::getResourceAsStream);
  }

  /** As {@link #load(Map)}, reading files through {@code resources} (null when missing). */
  // @spec CFG-CONF-001, CFG-CONF-002, CFG-CONF-003
  static AppConfig load(Map<String, String> environment, Function<String, InputStream> resources) {
    Profile profile = profile(environment.get("OPEX_PROFILE"));
    SettingsFile file =
        SettingsFile.load(
            "config/application-" + profile.name().toLowerCase(Locale.ROOT) + ".yaml",
            resources,
            Set.of(RECOVERY_WINDOW, BASE_DELAY, MAX_DELAY, MAX_ATTEMPTS, API_BASE_URL));
    Duration baseDelay =
        file.required(BASE_DELAY, v -> duration(v, Duration.ofSeconds(1), Duration.ofHours(12)));
    return new AppConfig(
        profile,
        file.required(RECOVERY_WINDOW, v -> integer(v, 1, 31)),
        baseDelay,
        file.required(MAX_DELAY, v -> duration(v, baseDelay, Duration.ofHours(12))),
        file.required(MAX_ATTEMPTS, v -> integer(v, 1, 10)),
        file.required(API_BASE_URL, AppConfig::httpsUrl));
  }

  // @spec CFG-PRO-001
  private static Profile profile(String value) {
    return Arrays.stream(Profile.values())
        .filter(p -> p.name().equals(value))
        .findFirst()
        .orElseThrow(
            () -> new ConfigurationException("OPEX_PROFILE must be LOCAL, QA or PROD", null));
  }

  private static Integer integer(JsonNode value, int min, int max) {
    return value.isInt() && value.intValue() >= min && value.intValue() <= max
        ? value.intValue()
        : null;
  }

  private static Duration duration(JsonNode value, Duration min, Duration max) {
    Duration duration = Duration.parse(value.textValue());
    return duration.compareTo(min) >= 0 && duration.compareTo(max) <= 0 ? duration : null;
  }

  private static URI httpsUrl(JsonNode value) {
    URI url = URI.create(value.textValue());
    boolean valid =
        "https".equals(url.getScheme())
            && url.getHost() != null
            && url.getRawQuery() == null
            && url.getRawFragment() == null;
    return valid ? url : null;
  }
}
