package com.sawsonh.opex.collector.aws.secrets;

import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.util.Map;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;

/** Reads secrets from AWS Secrets Manager's {@code SecretString}. */
public final class AwsSecretsManagerSecretProvider implements SecretProvider {

  private final SecretsManagerClient secretsManager;

  public AwsSecretsManagerSecretProvider(SecretsManagerClient secretsManager) {
    this.secretsManager = secretsManager;
  }

  @Override
  public String plaintext(String secretName) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public Map<String, String> keyValues(String secretName) {
    throw new UnsupportedOperationException("not implemented");
  }
}
