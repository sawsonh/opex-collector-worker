package com.sawsonh.opex.collector.wiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.infrastructure.github.GitHubToken;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoConnectionSettings;
import com.sawsonh.opex.collector.infrastructure.secrets.CachingSecretProvider;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretUnavailableException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SecretsTest {

  static final String MONGO = "opex/qa/shared/mongodb";
  static final String TOKEN = "opex/qa/github-token";

  /** A secret store that counts reads and can be told to fail. */
  static final class FakeStore implements SecretProvider {
    final Map<String, Map<String, String>> keyValues = new HashMap<>();
    final Map<String, String> plaintext = new HashMap<>();
    final AtomicInteger reads = new AtomicInteger();
    int failuresLeft;

    @Override
    public String plaintext(String secretName) {
      reads.incrementAndGet();
      failIfAsked(secretName);
      return plaintext.get(secretName);
    }

    @Override
    public Map<String, String> keyValues(String secretName) {
      reads.incrementAndGet();
      failIfAsked(secretName);
      return keyValues.get(secretName);
    }

    void failIfAsked(String secretName) {
      if (failuresLeft > 0) {
        failuresLeft--;
        throw new SecretUnavailableException(secretName, null);
      }
    }
  }

  final FakeStore store = new FakeStore();

  Map<String, String> mongoSecret() {
    Map<String, String> secret = new HashMap<>();
    secret.put("mongodb-uri", "mongodb+srv://cluster0.example.mongodb.net");
    secret.put("mongodb-user", "collector-qa");
    secret.put("mongodb-pass", "s3cr3t-pa55");
    secret.put("mongodb-database", "opex_qa");
    return secret;
  }

  @Nested
  class Caching {

    // @spec CFG-SEC-001, CFG-SEC-002
    @Test
    void readsEachSecretOncePerNameAndForm() {
      store.plaintext.put(TOKEN, "ghp_token");
      store.keyValues.put(MONGO, mongoSecret());
      CachingSecretProvider cache = new CachingSecretProvider(store);
      for (int i = 0; i < 3; i++) {
        assertThat(cache.plaintext(TOKEN)).isEqualTo("ghp_token");
        assertThat(cache.keyValues(MONGO)).containsEntry("mongodb-database", "opex_qa");
      }
      assertThat(store.reads).hasValue(2);
    }

    // @spec CFG-SEC-002
    @Test
    void doesNotCacheAFailedRead() {
      store.plaintext.put(TOKEN, "ghp_token");
      store.failuresLeft = 1;
      CachingSecretProvider cache = new CachingSecretProvider(store);
      assertThatThrownBy(() -> cache.plaintext(TOKEN))
          .isInstanceOf(SecretUnavailableException.class);
      assertThat(cache.plaintext(TOKEN)).isEqualTo("ghp_token");
    }
  }

  @Nested
  class MongoSettings {

    // @spec CFG-SEC-003
    @Test
    void readsTheFourKeysOnFirstUse() {
      store.keyValues.put(MONGO, mongoSecret());
      MongoSettingsSupplier supplier = new MongoSettingsSupplier(store, MONGO);
      assertThat(store.reads).hasValue(0);
      assertThat(supplier.get())
          .isEqualTo(
              new MongoConnectionSettings(
                  "mongodb+srv://cluster0.example.mongodb.net",
                  "collector-qa",
                  "s3cr3t-pa55",
                  "opex_qa"));
    }

    // @spec CFG-SEC-003
    @ParameterizedTest
    @ValueSource(strings = {"mongodb-uri", "mongodb-user", "mongodb-pass", "mongodb-database"})
    void namesAMissingOrBlankKey(String key) {
      Map<String, String> secret = mongoSecret();
      secret.remove(key);
      store.keyValues.put(MONGO, secret);
      assertThatThrownBy(() -> new MongoSettingsSupplier(store, MONGO).get())
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining(key)
          .hasMessageNotContaining("s3cr3t-pa55");

      secret.put(key, "  ");
      assertThatThrownBy(() -> new MongoSettingsSupplier(store, MONGO).get())
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining(key);
    }

    // @spec CFG-SEC-005
    @Test
    void remembersSuccessAndRetriesAfterFailure() {
      store.keyValues.put(MONGO, mongoSecret());
      store.failuresLeft = 1;
      MongoSettingsSupplier supplier = new MongoSettingsSupplier(store, MONGO);
      assertThatThrownBy(supplier::get).isInstanceOf(SecretUnavailableException.class);
      supplier.get();
      supplier.get();
      assertThat(store.reads).hasValue(2);
    }
  }

  @Nested
  class Token {

    // @spec CFG-SEC-004
    @Test
    void returnsTheTrimmedToken() {
      store.plaintext.put(TOKEN, "  ghp_token\n");
      assertThat(new GitHubTokenSupplier(store, TOKEN).get())
          .isEqualTo(new GitHubToken("ghp_token"));
    }

    // @spec CFG-SEC-004
    @Test
    void namesTheSecretWhenTheTokenIsBlank() {
      store.plaintext.put(TOKEN, " \n");
      assertThatThrownBy(() -> new GitHubTokenSupplier(store, TOKEN).get())
          .isInstanceOf(ConfigurationException.class)
          .hasMessageContaining(TOKEN);
    }

    // @spec CFG-SEC-005
    @Test
    void remembersSuccessAndRetriesAfterFailure() {
      store.plaintext.put(TOKEN, "ghp_token");
      store.failuresLeft = 1;
      GitHubTokenSupplier supplier = new GitHubTokenSupplier(store, TOKEN);
      assertThatThrownBy(supplier::get).isInstanceOf(SecretUnavailableException.class);
      supplier.get();
      supplier.get();
      assertThat(store.reads).hasValue(2);
    }
  }

  // @spec CFG-SEC-006
  @Test
  void neverPrintsSecretValues() {
    MongoConnectionSettings settings =
        new MongoConnectionSettings(
            "mongodb+srv://u:p@cluster0.example.mongodb.net",
            "collector-qa",
            "s3cr3t-pa55",
            "opex_qa");
    for (String printed : List.of(settings.toString(), new GitHubToken("ghp_token").toString())) {
      assertThat(printed)
          .doesNotContain("s3cr3t-pa55")
          .doesNotContain("collector-qa")
          .doesNotContain("cluster0")
          .doesNotContain("ghp_token");
    }
  }
}
