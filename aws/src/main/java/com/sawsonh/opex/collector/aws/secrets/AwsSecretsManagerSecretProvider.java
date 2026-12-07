package com.sawsonh.opex.collector.aws.secrets;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretUnavailableException;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;

/** Reads secrets from AWS Secrets Manager's {@code SecretString}. */
// @spec AWS-SEC-003
public final class AwsSecretsManagerSecretProvider implements SecretProvider {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

  private final SecretsManagerClient secretsManager;

  public AwsSecretsManagerSecretProvider(SecretsManagerClient secretsManager) {
    this.secretsManager = secretsManager;
  }

  // @spec AWS-SEC-001
  @Override
  public String plaintext(String secretName) {
    String value;
    try {
      value =
          secretsManager
              .getSecretValue(GetSecretValueRequest.builder().secretId(secretName).build())
              .secretString();
    } catch (SdkException e) {
      throw new SecretUnavailableException("Secret " + secretName + " can't be read", e);
    }
    if (value == null || value.isEmpty()) {
      throw new SecretUnavailableException("Secret " + secretName + " has no text value", null);
    }
    return value;
  }

  // @spec AWS-SEC-002
  @Override
  public Map<String, String> keyValues(String secretName) {
    JsonNode json = parse(plaintext(secretName));
    if (json == null || !json.isObject()) {
      throw notKeyValues(secretName);
    }
    Map<String, String> values = new HashMap<>();
    for (Map.Entry<String, JsonNode> field : json.properties()) {
      if (!field.getValue().isTextual()) {
        throw notKeyValues(secretName);
      }
      values.put(field.getKey(), field.getValue().textValue());
    }
    return Map.copyOf(values);
  }

  /** Null if the text isn't JSON; the parser's error could quote the secret, so it's dropped. */
  private static JsonNode parse(String text) {
    try {
      return JSON.readTree(text);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static SecretUnavailableException notKeyValues(String secretName) {
    return new SecretUnavailableException(
        "Secret " + secretName + " isn't a JSON object of strings", null);
  }
}
