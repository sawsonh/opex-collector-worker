package com.sawsonh.opex.collector.domain.model;

/** An external source the collector ingests from. */
public enum Collector {
  GITHUB("github");

  private final String value;

  Collector(String value) {
    this.value = value;
  }

  /** The value used on the wire, for example {@code github}. */
  public String value() {
    return value;
  }
}
