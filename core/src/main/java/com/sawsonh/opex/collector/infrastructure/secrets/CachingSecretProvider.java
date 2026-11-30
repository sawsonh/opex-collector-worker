package com.sawsonh.opex.collector.infrastructure.secrets;

import java.util.Map;

/** Reads each secret once per name and form, and keeps it in memory. Failures aren't cached. */
public final class CachingSecretProvider implements SecretProvider {

  private final SecretProvider delegate;

  public CachingSecretProvider(SecretProvider delegate) {
    this.delegate = delegate;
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
