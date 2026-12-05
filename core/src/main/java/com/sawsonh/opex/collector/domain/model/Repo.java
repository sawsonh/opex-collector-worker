package com.sawsonh.opex.collector.domain.model;

import java.util.Locale;

/** A GitHub repository, with the owner and name as given. */
public record Repo(String owner, String name) implements SourceTarget {

  /** The lowercase {@code owner/repo}. */
  @Override
  public SourceUnit sourceUnit() {
    return new SourceUnit((owner + "/" + name).toLowerCase(Locale.ROOT));
  }

  /** {@code https://github.com/<owner>/<name>}, in this record's casing. */
  public String url() {
    return "https://github.com/" + owner + "/" + name;
  }
}
