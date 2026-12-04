package com.sawsonh.opex.collector.domain.model;

import java.util.Locale;
import java.util.regex.Pattern;

/** A tenant's ObjectId, held as 24 lowercase hexadecimal characters. */
public record TenantId(String value) {

  private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{24}");

  public TenantId {
    if (!isValid(value) || !value.equals(value.toLowerCase(Locale.ROOT))) {
      throw new IllegalArgumentException("not a lowercase tenant ID");
    }
  }

  /**
   * Parses 24 hexadecimal characters in any case; throws {@link IllegalArgumentException}
   * otherwise.
   */
  public static TenantId parse(String text) {
    if (!isValid(text)) {
      throw new IllegalArgumentException("not a tenant ID");
    }
    return new TenantId(text.toLowerCase(Locale.ROOT));
  }

  /** Whether {@code text} is 24 hexadecimal characters, in any case. */
  public static boolean isValid(String text) {
    return text != null && HEX.matcher(text).matches();
  }
}
