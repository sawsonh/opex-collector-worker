package com.sawsonh.opex.collector.application.port.out;

import java.time.LocalDate;

/** One hour of one day has more results than the source's search can return. */
public final class SearchLimitExceededException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final LocalDate day;
  private final int hour;

  public SearchLimitExceededException(LocalDate day, int hour) {
    super("hour " + hour + " on " + day + " over 1000 results");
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
