package com.sawsonh.opex.collector.domain.model;

import java.util.UUID;

/** Identifies one work-item chain. */
public record CorrelationId(UUID value) {

  /** The canonical lowercase form. */
  @Override
  public String toString() {
    throw new UnsupportedOperationException("not implemented");
  }
}
