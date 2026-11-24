package com.sawsonh.opex.collector.domain.model;

/** A GitHub repository, with the owner and name as given. */
public record Repo(String owner, String name) implements SourceTarget {

  /** The lowercase {@code owner/repo}. */
  @Override
  public SourceUnit sourceUnit() {
    throw new UnsupportedOperationException("not implemented");
  }

  /** {@code https://github.com/<owner>/<name>}, in this record's casing. */
  public String url() {
    throw new UnsupportedOperationException("not implemented");
  }
}
