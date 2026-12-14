package com.sawsonh.opex.collector.application.port.out;

import com.sawsonh.opex.collector.domain.model.Repo;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Reads merged pull requests from GitHub. Failures surface as the {@code Source*} exceptions in
 * this package.
 */
public interface GitHubPullRequestSource {

  /** Starts a new work item: resets the rate-limit waiting budget (10 s) and cost estimates. */
  void startWorkItem();

  /** The repository's canonical {@code owner/name}, or empty if GitHub returns no repository. */
  Optional<String> canonicalName(Repo repo);

  /** Every PR merged in the UTC day, with its details complete. */
  List<GitHubPullRequest> mergedOn(Repo repo, LocalDate day);
}
