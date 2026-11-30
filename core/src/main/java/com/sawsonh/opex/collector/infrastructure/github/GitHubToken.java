package com.sawsonh.opex.collector.infrastructure.github;

/** The shared GitHub token. Never printed. */
public record GitHubToken(String value) {
  @Override
  public String toString() {
    return "GitHubToken[***]";
  }
}
