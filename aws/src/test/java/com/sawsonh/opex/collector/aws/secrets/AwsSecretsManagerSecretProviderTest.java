package com.sawsonh.opex.collector.aws.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.infrastructure.secrets.SecretUnavailableException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueResponse;
import software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException;

class AwsSecretsManagerSecretProviderTest {

  static final String NAME = "opex/qa/shared/mongodb";
  static final String SENSITIVE = "s3cr3t-pa55";

  /** Answers GetSecretValue from a map of canned responses; unknown names are not found. */
  static final class FakeSecretsManager implements SecretsManagerClient {
    final Map<String, GetSecretValueResponse> secrets = new HashMap<>();
    boolean clientError;

    @Override
    public GetSecretValueResponse getSecretValue(GetSecretValueRequest request) {
      if (clientError) {
        throw SdkClientException.create("unable to connect");
      }
      GetSecretValueResponse response = secrets.get(request.secretId());
      if (response == null) {
        throw ResourceNotFoundException.builder().message("not found").build();
      }
      return response;
    }

    @Override
    public String serviceName() {
      return "secretsmanager";
    }

    @Override
    public void close() {}
  }

  final FakeSecretsManager secretsManager = new FakeSecretsManager();
  final AwsSecretsManagerSecretProvider provider =
      new AwsSecretsManagerSecretProvider(secretsManager);

  void put(String value) {
    secretsManager.secrets.put(
        NAME, GetSecretValueResponse.builder().name(NAME).secretString(value).build());
  }

  // @spec AWS-SEC-001
  @Test
  void returnsTheWholeSecretString() {
    put("  ghp_token\n");
    assertThat(provider.plaintext(NAME)).isEqualTo("  ghp_token\n");
  }

  // @spec AWS-SEC-002
  @Test
  void parsesAJsonObjectOfStrings() {
    put(
        "{\"mongodb-uri\": \"mongodb+srv://c.example.net\", \"mongodb-pass\": \""
            + SENSITIVE
            + "\"}");
    assertThat(provider.keyValues(NAME))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("mongodb-uri", "mongodb+srv://c.example.net", "mongodb-pass", SENSITIVE));
  }

  // @spec AWS-SEC-003
  @Test
  void failsCleanlyForAMissingSecret() {
    assertThatThrownBy(() -> provider.plaintext(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
    assertThatThrownBy(() -> provider.keyValues(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
  }

  // @spec AWS-SEC-003
  @Test
  void failsCleanlyForABinaryOnlySecret() {
    secretsManager.secrets.put(
        NAME,
        GetSecretValueResponse.builder()
            .name(NAME)
            .secretBinary(SdkBytes.fromUtf8String(SENSITIVE))
            .build());
    assertThatThrownBy(() -> provider.plaintext(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME)
        .hasMessageNotContaining(SENSITIVE);
    assertThatThrownBy(() -> provider.keyValues(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
  }

  // @spec AWS-SEC-003
  @Test
  void failsCleanlyForAnEmptySecret() {
    put("");
    assertThatThrownBy(() -> provider.plaintext(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
    assertThatThrownBy(() -> provider.keyValues(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
  }

  // @spec AWS-SEC-003
  @ParameterizedTest
  @ValueSource(
      strings = {
        SENSITIVE,
        "[\"" + SENSITIVE + "\"]",
        "\"" + SENSITIVE + "\"",
        "{\"mongodb-pass\": \"" + SENSITIVE + "\", \"port\": 27017}",
        "{\"mongodb-pass\": \"" + SENSITIVE + "\", \"nested\": {\"a\": \"b\"}}",
        "{\"mongodb-pass\": \"" + SENSITIVE + "\", \"none\": null}",
        "{\"mongodb-pass\": \"" + SENSITIVE + "\""
      })
  void failsCleanlyWhenTheSecretIsNotAJsonObjectOfStrings(String value) {
    put(value);
    assertThatThrownBy(() -> provider.keyValues(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME)
        .satisfies(e -> assertThat(chain(e)).doesNotContain(SENSITIVE));
  }

  // @spec AWS-SEC-003
  @Test
  void failsCleanlyWhenTheSdkCallFails() {
    secretsManager.clientError = true;
    assertThatThrownBy(() -> provider.plaintext(NAME))
        .isInstanceOf(SecretUnavailableException.class)
        .hasMessageContaining(NAME);
  }

  /** Every message in the cause chain, so a parser's echo of the content is caught too. */
  static String chain(Throwable e) {
    StringBuilder all = new StringBuilder();
    for (Throwable t = e; t != null; t = t.getCause()) {
      all.append(t).append('\n');
    }
    return all.toString();
  }
}
