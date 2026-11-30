package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestRepository;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.util.List;

/** Curated PRs in {@code raw_github_prs}, replaced range by range. */
public final class MongoGitHubPullRequestRepository implements GitHubPullRequestRepository {

  private final MongoClientHolder holder;

  public MongoGitHubPullRequestRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  @Override
  public void replaceRange(TenantId tenant, SourceUnit repo, Period period, List<PullRequest> prs) {
    throw new UnsupportedOperationException("not implemented");
  }
}
