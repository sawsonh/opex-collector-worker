package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.infrastructure.github.GitHubToken;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.util.function.Supplier;

/** Reads and checks the GitHub token on first use; remembers success, retries after failure. */
public final class GitHubTokenSupplier implements Supplier<GitHubToken> {

  private final SecretProvider secrets;
  private final String secretName;

  public GitHubTokenSupplier(SecretProvider secrets, String secretName) {
    this.secrets = secrets;
    this.secretName = secretName;
  }

  @Override
  public GitHubToken get() {
    throw new UnsupportedOperationException("not implemented");
  }
}
