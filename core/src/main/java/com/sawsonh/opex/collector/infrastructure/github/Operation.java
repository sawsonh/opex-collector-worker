package com.sawsonh.opex.collector.infrastructure.github;

/** The kinds of GitHub request, each with its own cost. */
enum Operation {
  REPOSITORY_LOOKUP("repository lookup"),
  SEARCH("search"),
  FOLLOW_UP("follow-up");

  private final String label;

  Operation(String label) {
    this.label = label;
  }

  @Override
  public String toString() {
    return label;
  }
}
