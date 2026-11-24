package com.sawsonh.opex.collector.domain.model;

/** A tenant's ObjectId, held as 24 lowercase hexadecimal characters. */
public record TenantId(String value) {

  /**
   * Parses 24 hexadecimal characters in any case; throws {@link IllegalArgumentException}
   * otherwise.
   */
  public static TenantId parse(String text) {
    throw new UnsupportedOperationException("not implemented");
  }

  /** Whether {@code text} is 24 hexadecimal characters, in any case. */
  public static boolean isValid(String text) {
    throw new UnsupportedOperationException("not implemented");
  }
}
