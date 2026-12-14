package com.sawsonh.opex.collector.application.port.out;

import java.util.List;

/** Reads the tenant source configuration. */
public interface SourceConfigRepository {
  List<ConfiguredSourceUnit> configuredSourceUnits();
}
