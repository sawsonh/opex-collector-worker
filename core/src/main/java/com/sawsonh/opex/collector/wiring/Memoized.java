package com.sawsonh.opex.collector.wiring;

import java.util.function.Supplier;

/** Remembers the first successful result; a failed call is tried again next time. */
// @spec CFG-SEC-005
final class Memoized<T> implements Supplier<T> {

  private final Supplier<T> source;
  private T value;

  Memoized(Supplier<T> source) {
    this.source = source;
  }

  @Override
  public synchronized T get() {
    if (value == null) {
      value = source.get();
    }
    return value;
  }
}
