package com.sawsonh.opex.collector.infrastructure.secrets;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Reads each secret once per name and form, and keeps it in memory. Failures aren't cached. */
public final class CachingSecretProvider implements SecretProvider {

  private final SecretProvider delegate;
  private final Map<String, String> plaintexts = new ConcurrentHashMap<>();
  private final Map<String, Map<String, String>> keyValues = new ConcurrentHashMap<>();

  public CachingSecretProvider(SecretProvider delegate) {
    this.delegate = delegate;
  }

  // @spec CFG-SEC-001, CFG-SEC-002
  @Override
  public String plaintext(String secretName) {
    return plaintexts.computeIfAbsent(secretName, delegate::plaintext);
  }

  // @spec CFG-SEC-001, CFG-SEC-002
  @Override
  public Map<String, String> keyValues(String secretName) {
    return keyValues.computeIfAbsent(secretName, name -> Map.copyOf(delegate.keyValues(name)));
  }
}
