package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.util.List;

/** Stores curated GitHub pull requests. */
public interface GitHubPullRequestRepository {

  /** Replaces the tenant's PRs for the repo merged within the period with {@code prs}. */
  void replaceRange(TenantId tenant, SourceUnit repo, Period period, List<PullRequest> prs);
}
