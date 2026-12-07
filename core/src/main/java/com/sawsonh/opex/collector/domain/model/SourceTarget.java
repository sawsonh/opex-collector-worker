package com.sawsonh.opex.collector.domain.model;

/** What a collector's work item points at, such as a GitHub repo. */
public interface SourceTarget {

  /** The normalised source unit this target belongs to. */
  SourceUnit sourceUnit();
}
