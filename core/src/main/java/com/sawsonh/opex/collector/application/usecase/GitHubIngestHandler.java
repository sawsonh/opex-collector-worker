package com.sawsonh.opex.collector.application.usecase;

import com.sawsonh.opex.collector.application.execution.CollectionHandler;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestRepository;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestSource;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import java.time.Clock;

/** The collection handler for {@code github}. One instance serves one invocation at a time. */
public final class GitHubIngestHandler implements CollectionHandler {

  private final GitHubPullRequestSource source;
  private final GitHubPullRequestRepository repository;
  private final Clock clock;

  public GitHubIngestHandler(
      GitHubPullRequestSource source, GitHubPullRequestRepository repository, Clock clock) {
    this.source = source;
    this.repository = repository;
    this.clock = clock;
  }

  @Override
  public Result<Void> collect(IngestCommand command) {
    throw new UnsupportedOperationException("not implemented");
  }

  @Override
  public Result<AggregateWorkItem> aggregateWorkItem(
      IngestCommand command, CorrelationId correlationId) {
    throw new UnsupportedOperationException("not implemented");
  }
}
