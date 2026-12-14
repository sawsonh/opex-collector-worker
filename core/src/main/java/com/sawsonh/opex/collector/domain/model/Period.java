package com.sawsonh.opex.collector.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** An inclusive range of UTC calendar days. */
public record Period(LocalDate start, LocalDate end) {

  public Period {
    if (end.isBefore(start)) {
      throw new IllegalArgumentException("period ends before it starts");
    }
  }

  /** Whether {@code instant} falls on one of the period's UTC days. */
  public boolean contains(Instant instant) {
    LocalDate day = LocalDate.ofInstant(instant, ZoneOffset.UTC);
    return !day.isBefore(start) && !day.isAfter(end);
  }

  /** The number of days in the period, counting both ends. */
  public long days() {
    return ChronoUnit.DAYS.between(start, end) + 1;
  }
}
