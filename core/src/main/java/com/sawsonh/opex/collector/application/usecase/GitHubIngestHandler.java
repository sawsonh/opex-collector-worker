package com.sawsonh.opex.collector.application.usecase;

import com.sawsonh.opex.collector.application.execution.CollectionHandler;
import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestRepository;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestSource;
import com.sawsonh.opex.collector.application.port.out.SearchLimitExceededException;
import com.sawsonh.opex.collector.application.port.out.SourceAuthFailedException;
import com.sawsonh.opex.collector.application.port.out.SourceRateLimitedException;
import com.sawsonh.opex.collector.application.port.out.SourceUnavailableException;
import com.sawsonh.opex.collector.application.port.out.UnexpectedSourceResponseException;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.Repo;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The collection handler for {@code github}. One instance serves one invocation at a time. */
public final class GitHubIngestHandler implements CollectionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(GitHubIngestHandler.class);

  private final GitHubPullRequestSource source;
  private final GitHubPullRequestRepository repository;
  private final Clock clock;

  /** The canonical repo {@code collect} resolved, until its hand-over takes it. */
  private final Map<IngestCommand, Repo> resolved = new ConcurrentHashMap<>();

  public GitHubIngestHandler(
      GitHubPullRequestSource source, GitHubPullRequestRepository repository, Clock clock) {
    this.source = source;
    this.repository = repository;
    this.clock = clock;
  }

  // @spec GHI-COL-001, GHI-COL-004, GHI-COL-005, GHI-COL-006, GHI-COL-007, GHI-COL-008
  @Override
  public Result<Void> collect(IngestCommand command) {
    resolved.clear();
    return attempt(
        () -> {
          Result<Repo> resolution = resolve(command);
          if (resolution instanceof Result.Rejected<Repo> rejected) {
            return new Result.Rejected<>(rejected.category(), rejected.detail());
          }
          Repo repo = (Repo) command.target();
          List<PullRequest> prs = new ArrayList<>();
          for (LocalDate day = command.period().start();
              !day.isAfter(command.period().end());
              day = day.plusDays(1)) {
            for (GitHubPullRequest pr : source.mergedOn(repo, day)) {
              if (command.period().contains(pr.mergedAt())) {
                prs.add(curate(command, pr));
              }
            }
          }
          repository.replaceRange(command.tenant(), repo.sourceUnit(), command.period(), prs);
          resolved.put(command, ((Result.Ok<Repo>) resolution).value());
          return Result.ok();
        });
  }

  // @spec GHI-HO-001, GHI-HO-002, GHI-HO-003
  @Override
  public Result<AggregateWorkItem> aggregateWorkItem(
      IngestCommand command, CorrelationId correlationId) {
    Repo known = resolved.remove(command);
    return attempt(
        () -> {
          Result<Repo> resolution = known == null ? resolve(command) : Result.ok(known);
          if (resolution instanceof Result.Rejected<Repo> rejected) {
            return new Result.Rejected<>(rejected.category(), rejected.detail());
          }
          return Result.ok(
              new AggregateWorkItem(
                  command.tenant(),
                  command.collector(),
                  command.period(),
                  ((Result.Ok<Repo>) resolution).value(),
                  correlationId));
        });
  }

  /** The repo in its canonical casing, or a rejection. Starts the work item's GitHub budget. */
  // @spec GHI-COL-002, GHI-COL-003, GHI-COL-009
  private Result<Repo> resolve(IngestCommand command) {
    source.startWorkItem();
    Optional<String> canonical = source.canonicalName((Repo) command.target());
    if (canonical.isEmpty()) {
      return new Result.Rejected<>(RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found");
    }
    String name = canonical.get();
    if (!name.toLowerCase(Locale.ROOT).equals(command.target().sourceUnit().key())) {
      return new Result.Rejected<>(RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name");
    }
    int slash = name.indexOf('/');
    return Result.ok(new Repo(name.substring(0, slash), name.substring(slash + 1)));
  }

  // @spec GHI-API-005, GHI-RL-003, GHI-RL-004
  // @spec GHI-ERR-001, GHI-ERR-002, GHI-ERR-003, GHI-ERR-004
  private static <T> Result<T> attempt(Supplier<Result<T>> step) {
    try {
      return step.get();
    } catch (SearchLimitExceededException e) {
      return new Result.Rejected<>(RejectionCategory.SEARCH_LIMIT_EXCEEDED, e.getMessage());
    } catch (SourceRateLimitedException e) {
      return failed(FailureCategory.SOURCE_RATE_LIMITED, e);
    } catch (SourceUnavailableException e) {
      return failed(FailureCategory.SOURCE_UNAVAILABLE, e);
    } catch (SourceAuthFailedException e) {
      return failed(FailureCategory.SOURCE_AUTH_FAILED, e);
    } catch (UnexpectedSourceResponseException e) {
      return failed(FailureCategory.UNEXPECTED, e);
    } catch (DataStoreUnavailableException e) {
      return failed(FailureCategory.DATA_STORE_UNAVAILABLE, e);
    }
  }

  private static <T> Result<T> failed(FailureCategory category, RuntimeException e) {
    LOG.warn("GitHub ingest failed: {}", category, e);
    return new Result.Failed<>(category);
  }

  // @spec GHI-CUR-001, GHI-CUR-004, GHI-CUR-005, GHI-CUR-006, GHI-CUR-009
  private PullRequest curate(IngestCommand command, GitHubPullRequest pr) {
    return new PullRequest(
        command.tenant().value() + ":" + command.target().sourceUnit().key() + ":" + pr.number(),
        pr.number(),
        participant(pr.author()),
        pr.createdAt(),
        pr.mergedAt(),
        pr.lastReadyForReviewAt(),
        new PullRequest.Size(
            pr.additions(),
            pr.deletions(),
            pr.changedFiles(),
            new PullRequest.FileChanges(
                count(pr, "ADDED", "COPIED"),
                count(pr, "DELETED"),
                count(pr, "MODIFIED", "CHANGED"),
                count(pr, "RENAMED"))),
        new PullRequest.Commits(
            pr.commitsTotal(),
            pr.committedDates().stream().min(Instant::compareTo).orElse(null),
            pr.committedDates().stream().max(Instant::compareTo).orElse(null)),
        reviews(pr),
        comments(pr),
        clock.instant());
  }

  private static int count(GitHubPullRequest pr, String... changeTypes) {
    List<String> counted = List.of(changeTypes);
    return (int) pr.fileChangeTypes().stream().filter(counted::contains).count();
  }

  // @spec GHI-CUR-007
  private static List<PullRequest.Review> reviews(GitHubPullRequest pr) {
    return pr.reviews().stream()
        .filter(r -> !"PENDING".equals(r.state()))
        .map(r -> new PullRequest.Review(participant(r.author()), r.state(), r.submittedAt()))
        .toList();
  }

  // @spec GHI-CUR-008
  private static List<PullRequest.Comment> comments(GitHubPullRequest pr) {
    List<PullRequest.Comment> comments = new ArrayList<>();
    pr.comments().forEach(c -> comments.add(comment(c, PullRequest.CommentKind.ISSUE)));
    pr.reviews().stream()
        .filter(r -> !"PENDING".equals(r.state()))
        .flatMap(r -> r.comments().stream())
        .forEach(c -> comments.add(comment(c, PullRequest.CommentKind.REVIEW)));
    return comments;
  }

  private static PullRequest.Comment comment(
      GitHubPullRequest.CommentData comment, PullRequest.CommentKind kind) {
    return new PullRequest.Comment(participant(comment.author()), kind, comment.createdAt());
  }

  // @spec GHI-CUR-002, GHI-CUR-003
  private static PullRequest.Participant participant(GitHubPullRequest.Actor actor) {
    return actor == null
        ? new PullRequest.Participant(null, false)
        : new PullRequest.Participant(actor.databaseId(), "Bot".equals(actor.typename()));
  }
}
