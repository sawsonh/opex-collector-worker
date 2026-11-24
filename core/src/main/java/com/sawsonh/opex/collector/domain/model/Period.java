package com.sawsonh.opex.collector.domain.model;

import java.time.LocalDate;

/** An inclusive range of UTC calendar days. */
public record Period(LocalDate start, LocalDate end) {

  /** The number of days in the period, counting both ends. */
  public long days() {
    throw new UnsupportedOperationException("not implemented");
  }
}
