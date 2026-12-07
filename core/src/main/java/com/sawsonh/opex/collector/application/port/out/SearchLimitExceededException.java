package com.sawsonh.opex.collector.application.port.out;

import java.time.LocalDate;

/** One hour of one day has more results than the source's search can return. */
public final class SearchLimitExceededException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final LocalDate day;
  private final int hour;

  public SearchLimitExceededException(LocalDate day, int hour) {
    super(String.format("hour %02d on %s over 1000 results", hour, day));
    this.day = day;
    this.hour = hour;
  }

  public LocalDate day() {
    return day;
  }

  public int hour() {
    return hour;
  }
}
