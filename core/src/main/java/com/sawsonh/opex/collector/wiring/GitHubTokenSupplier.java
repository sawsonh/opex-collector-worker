package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.infrastructure.github.GitHubToken;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.util.function.Supplier;

/** Reads and checks the GitHub token on first use; remembers success, retries after failure. */
public final class GitHubTokenSupplier implements Supplier<GitHubToken> {

  private final Supplier<GitHubToken> token;

  public GitHubTokenSupplier(SecretProvider secrets, String secretName) {
    this.token = new Memoized<>(() -> read(secrets, secretName));
  }

  @Override
  public GitHubToken get() {
    return token.get();
  }

  // @spec CFG-SEC-004
  private static GitHubToken read(SecretProvider secrets, String secretName) {
    String value = secrets.plaintext(secretName);
    if (value == null || value.isBlank()) {
      throw new ConfigurationException("the secret " + secretName + " is blank", null);
    }
    return new GitHubToken(value.trim());
  }
}
