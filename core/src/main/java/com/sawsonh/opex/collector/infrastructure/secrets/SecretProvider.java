package com.sawsonh.opex.collector.infrastructure.secrets;

import java.util.Map;

/** Reads secrets from the host's secret store. Used only by composition roots. */
public interface SecretProvider {

  /** The secret's whole value. */
  String plaintext(String secretName);

  /** The secret as string key-value pairs. */
  Map<String, String> keyValues(String secretName);
}
