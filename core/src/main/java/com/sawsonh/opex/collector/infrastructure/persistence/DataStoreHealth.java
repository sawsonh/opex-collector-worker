package com.sawsonh.opex.collector.infrastructure.persistence;

/** Checks that the data store answers, without reading or writing data. */
public interface DataStoreHealth {
  void checkHealth();
}
