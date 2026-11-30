package com.sawsonh.opex.collector.wiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class AppConfigTest {

  static final String VALID =
      """
      workItem:
        recoveryWindowDays: 7
      retry:
        baseDelay: PT1M
        maxDelay: PT15M
        maxAttempts: 4
      github:
        apiBaseUrl: https://api.github.com
      """;

  static Function<String, InputStream> serving(String file, String yaml) {
    return name ->
        name.equals(file) ? new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)) : null;
  }

  static AppConfig loadQa(String yaml) {
    return AppConfig.load(
        Map.of("OPEX_PROFILE", "QA"), serving("config/application-qa.yaml", yaml));
  }

  @Nested
  class Profiles {

    // @spec CFG-PRO-001
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "qa", "Prod", "DEV", "PRODUCTION"})
    void rejectsAnythingButTheThreeProfiles(String value) {
      assertThatThrownBy(() -> AppConfig.load(Map.of("OPEX_PROFILE", value), serving("x", VALID)))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("OPEX_PROFILE");
    }

    // @spec CFG-PRO-001
    @Test
    void rejectsAMissingProfile() {
      assertThatThrownBy(() -> AppConfig.load(Map.of(), serving("x", VALID)))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("OPEX_PROFILE");
    }

    // @spec CFG-CONF-001
    @Test
    void loadsTheProfilesFileIntoTypedValues() {
      AppConfig config = loadQa(VALID);
      assertThat(config)
          .isEqualTo(
              new AppConfig(
                  Profile.QA,
                  7,
                  Duration.ofMinutes(1),
                  Duration.ofMinutes(15),
                  4,
                  URI.create("https://api.github.com")));
    }
  }

  @Nested
  class Validation {

    // @spec CFG-CONF-002, CFG-CONF-003
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "recoveryWindowDays: 7|recoveryWindowDays: 0|workItem.recoveryWindowDays",
          "recoveryWindowDays: 7|recoveryWindowDays: 32|workItem.recoveryWindowDays",
          "recoveryWindowDays: 7|recoveryWindowDays: seven|workItem.recoveryWindowDays",
          "baseDelay: PT1M|baseDelay: PT0.5S|retry.baseDelay",
          "baseDelay: PT1M|baseDelay: 60|retry.baseDelay",
          "maxDelay: PT15M|maxDelay: PT30S|retry.maxDelay",
          "maxDelay: PT15M|maxDelay: PT13H|retry.maxDelay",
          "maxAttempts: 4|maxAttempts: 0|retry.maxAttempts",
          "maxAttempts: 4|maxAttempts: 11|retry.maxAttempts",
          "apiBaseUrl: https://api.github.com|apiBaseUrl: http://api.github.com|github.apiBaseUrl",
          "apiBaseUrl: https://api.github.com|apiBaseUrl: /graphql|github.apiBaseUrl",
          "apiBaseUrl: https://api.github.com|apiBaseUrl: https://api.github.com?x=1|github.apiBaseUrl"
        })
    void rejectsAValueOutsideItsRuleNamingTheKeyNotTheValue(String good, String bad, String key) {
      String badValue = bad.substring(bad.indexOf(':') + 2);
      assertThatThrownBy(() -> loadQa(VALID.replace(good, bad)))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining(key)
          .hasMessageContaining("application-qa.yaml")
          .hasMessageNotContaining(badValue);
    }

    // @spec CFG-CONF-003
    @Test
    void rejectsAMissingKey() {
      assertThatThrownBy(() -> loadQa(VALID.replace("    maxAttempts: 4\n", "")))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("retry.maxAttempts");
    }

    // @spec CFG-CONF-003
    @Test
    void rejectsAnUnknownKey() {
      assertThatThrownBy(() -> loadQa(VALID + "  timeout: PT5S\n"))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("github.timeout");
    }

    // @spec CFG-CONF-003
    @Test
    void rejectsAMissingOrUnreadableFile() {
      assertThatThrownBy(() -> AppConfig.load(Map.of("OPEX_PROFILE", "QA"), name -> null))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("application-qa.yaml");
      assertThatThrownBy(() -> loadQa("retry: [unclosed"))
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining("application-qa.yaml");
    }
  }

  @Nested
  class ProfileFiles {

    // @spec CFG-CONF-001, CFG-CONF-004
    @ParameterizedTest
    @EnumSource(Profile.class)
    void eachProfileFileHoldsTheAgreedValues(Profile profile) {
      Map<String, String> env = new HashMap<>();
      env.put("OPEX_PROFILE", profile.name());
      AppConfig config = AppConfig.load(env);
      assertThat(config.profile()).isEqualTo(profile);
      assertThat(config.recoveryWindowDays()).isEqualTo(7);
      assertThat(config.retryBaseDelay()).isEqualTo(Duration.ofMinutes(1));
      assertThat(config.retryMaxDelay()).isEqualTo(Duration.ofMinutes(15));
      assertThat(config.retryMaxAttempts()).isEqualTo(4);
      assertThat(config.githubApiBaseUrl()).isEqualTo(URI.create("https://api.github.com"));
    }

    // @spec CFG-CONF-004
    @ParameterizedTest
    @EnumSource(Profile.class)
    void noProfileFileHoldsSecretsOrAddresses(Profile profile) throws IOException {
      String file = "/config/application-" + profile.name().toLowerCase() + ".yaml";
      String text;
      try (InputStream in = getClass().getResourceAsStream(file)) {
        assertThat(in).as(file).isNotNull();
        text = new String(in.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
      }
      assertThat(text)
          .doesNotContain("mongodb")
          .doesNotContain("password")
          .doesNotContain("secret")
          .doesNotContain("token")
          .doesNotContain("sqs")
          .doesNotContain("arn:")
          .doesNotContain("opex_");
    }
  }
}
