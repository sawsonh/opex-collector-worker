package com.sawsonh.opex.collector.infrastructure.github;

import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestSource;
import com.sawsonh.opex.collector.domain.model.Repo;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/** The GitHub GraphQL adapter. Its rate-limit budget is per work item. */
public final class GitHubGraphQlClient implements GitHubPullRequestSource {

  private final URI apiBaseUrl;
  private final Supplier<GitHubToken> token;
  private final Sleeper sleeper;

  public GitHubGraphQlClient(URI apiBaseUrl, Supplier<GitHubToken> token, Sleeper sleeper) {
    this.apiBaseUrl = apiBaseUrl;
    this.token = token;
    this.sleeper = sleeper;
  }

  @Override
  public void startWorkItem() {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public Optional<String> canonicalName(Repo repo) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public List<GitHubPullRequest> mergedOn(Repo repo, LocalDate day) {
    throw new UnsupportedOperationException("not implemented");
  }

  /** Whether the HTTP client has been created yet (it is created on first use). */
  boolean httpClientCreated() {
    throw new UnsupportedOperationException("not implemented");
  }
}
